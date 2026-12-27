<#
Finds filenames that Omni has logged or saved, on this PC and on the phone.

  .\find-logged-filenames.ps1              asks for keywords, searches PC + phone
  .\find-logged-filenames.ps1 -SkipPhone   PC only
  .\find-logged-filenames.ps1 -All         every match instead of the first 10 per place

Separate keywords with commas; any one of them counts as a match, upper/lower case is ignored.
A space in a keyword also matches . _ - + and %20.

Read-only: results are only shown on screen, never written to a file. Keywords are asked for
instead of passed as arguments so they stay out of the PowerShell history, and never leave this PC.

The phone is read through the Hub's phone commands, which run inside the Omni app and so can see
its private files. The Omni app must be connected to the Hub. The Hub and the app keep recent
command output in memory, so the phone data is sent compressed instead of as readable text.
#>
param([switch]$SkipPhone, [switch]$All)

$maxShown = if ($All) { [int]::MaxValue } else { 10 }
$script:total = 0
$script:unread = @()
$script:incomplete = $false

$keywords = @((Read-Host 'Keywords (comma separated)') -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ })
if (-not $keywords) { Write-Host 'No keywords given.'; return }

# Names also appear URL-encoded in stream links, so look for both spellings.
$patterns = $keywords | ForEach-Object {
    ($_ -split '\s+' | ForEach-Object { "(?:$([regex]::Escape($_))|$([regex]::Escape([uri]::EscapeDataString($_))))" }) -join '(?:[\s._+-]|%20)+'
}
$finder = [regex]::new("(?i)(?:$($patterns -join '|'))")
# Prints the matches in one file or log, with a little text around each one.
# Saved app data can be a single huge line, so whole lines are never printed.
function Show-Matches([string]$Place, [string]$Text) {
    $snippets = [Collections.Generic.HashSet[string]]::new()
    foreach ($match in $finder.Matches($Text)) {
        $from = [Math]::Max(0, $match.Index - 80)
        $to = [Math]::Min($Text.Length, $match.Index + $match.Length + 80)
        $before = $Text.Substring($from, $match.Index - $from) -replace '(?s)^.*[\r\n]', ''
        $after = $Text.Substring($match.Index, $to - $match.Index) -replace '(?s)[\r\n].*$', ''
        [void]$snippets.Add(($before + $after).Trim())
    }
    if ($snippets.Count -eq 0) { return }
    $script:total += $snippets.Count
    Write-Host "`n$Place  ($($snippets.Count))" -ForegroundColor Cyan
    $snippets | Select-Object -First $maxShown | ForEach-Object { Write-Host "  $_" }
    if ($snippets.Count -gt $maxShown) { Write-Host "  ... $($snippets.Count - $maxShown) more, use -All" -ForegroundColor DarkGray }
}

# Opens with full sharing, because the Hub keeps its current logs open for writing.
function Read-SharedText([string]$Path) {
    $stream = [IO.FileStream]::new($Path, 'Open', 'Read', 'ReadWrite, Delete')
    try { [IO.StreamReader]::new($stream, [Text.Encoding]::UTF8).ReadToEnd() } finally { $stream.Dispose() }
}

# ---------- PC ----------
Write-Host "`nSearching this PC..." -ForegroundColor Yellow
$folders = @(
    "$env:LOCALAPPDATA\OmniHub"     # Hub, MCP, watchdog and gateway logs, book progress
    "$env:LOCALAPPDATA\OmniSync"    # old Hub's data
    "$env:APPDATA\OmniHub"          # assistant and voice history
    "$env:APPDATA\OmniSync"         # gateway tool logs, settings
    "$env:APPDATA\OmniZones"
    "$env:APPDATA\fomni"            # Fomni right-click menu errors
    "$env:APPDATA\com.fomni.explorer"
    "$env:LOCALAPPDATA\com.fomni.explorer"
) | Where-Object { Test-Path -LiteralPath $_ }

foreach ($folder in $folders) {
    Get-ChildItem -LiteralPath $folder -Recurse -File -ErrorAction SilentlyContinue |
        # OmniHub\config and EBWebView hold credentials and browser internals, not filename logs.
        Where-Object { $_.Extension -in '.log', '.old', '.json', '.jsonl', '.txt' -and $_.FullName -notmatch '\\(OmniHub\\config|EBWebView)\\' } |
        ForEach-Object {
            $path = $_.FullName
            try { Show-Matches $path (Read-SharedText $path) } catch { $script:unread += $path }
        }
}
# "Open on PC" can leave shortcuts in the Windows recent files list.
$recent = Get-ChildItem -LiteralPath "$env:APPDATA\Microsoft\Windows\Recent" -Filter *.lnk -ErrorAction SilentlyContinue
Show-Matches 'Windows recent files' (($recent | ForEach-Object BaseName) -join "`n")

# ---------- Phone ----------
$appData = '/data/user/0/com.omni.sync'
$packing = 'gzip -c | base64 -w 3900'   # also marks this script's own commands in the Hub's history

function Invoke-Hub([string]$Path, $Body) {
    $request = @{ Uri = "$hub$Path"; Headers = @{ 'x-omni-api-key' = $key }; UseBasicParsing = $true; TimeoutSec = 15 }
    if ($Body) { $request.Method = 'POST'; $request.ContentType = 'application/json'; $request.Body = ($Body | ConvertTo-Json) }
    # Decoded by hand: PowerShell 5.1 would otherwise garble letters such as ø.
    [Text.Encoding]::UTF8.GetString((Invoke-WebRequest @request).RawContentStream.ToArray()) | ConvertFrom-Json
}

# Runs one shell command inside the Omni app and returns its output.
function Invoke-Phone([string]$Device, [string]$Command) {
    $id = (Invoke-Hub '/api/phone/commands' @{ command = "@$Device shell $Command" }).id
    $clock = [Diagnostics.Stopwatch]::StartNew()
    while ($true) {
        Start-Sleep -Milliseconds 100
        $state = Invoke-Hub "/api/phone/commands/$id"
        if ($state.status -eq 'completed') { return $state.output }
        if ($state.status -eq 'failed') { throw "the phone reported an error: $($state.output)" }
        if ($state.status -eq 'queued' -and $clock.Elapsed.TotalSeconds -gt 15) { throw 'the phone did not respond' }
        if ($clock.Elapsed.TotalSeconds -gt 60) { throw 'the phone took too long' }
    }
}

# Returns everything a shell command prints. The Hub keeps at most 65536 characters per command,
# so it is fetched in compressed pieces. Working from the end backwards means lines that are
# added to a log meanwhile cannot leave a gap.
function Read-Phone([string]$Device, [string]$Source) {
    $left = [long](Invoke-Phone $Device "{ $Source; } 2>/dev/null | wc -c").Trim()
    if ($left -eq 0) { throw "the phone returned nothing for: $Source" }   # never pass this off as "no matches"
    $done = 0L
    $size = 160000L
    $pieces = [Collections.Generic.List[byte[]]]::new()
    while ($left -gt 0) {
        $take = [Math]::Min($size, $left)
        $packed = Invoke-Phone $Device "{ $Source; } 2>/dev/null | tail -c $($done + $take) | head -c $take | $packing"
        if ($packed.Length -ge 65000) { $size = [long]($size / 2); continue }   # did not fit: smaller piece
        $zipped = [IO.MemoryStream]::new([byte[]][Convert]::FromBase64String($packed))
        $unzip = [IO.Compression.GZipStream]::new($zipped, [IO.Compression.CompressionMode]::Decompress)
        $plain = [IO.MemoryStream]::new()
        $unzip.CopyTo($plain)
        $pieces.Insert(0, $plain.ToArray())
        $done += $take
        $left -= $take
    }
    $all = [IO.MemoryStream]::new()
    foreach ($piece in $pieces) { $all.Write($piece, 0, $piece.Length) }
    # Saved app data is JSON inside XML, which spells & ' and " differently.
    [Net.WebUtility]::HtmlDecode([Text.Encoding]::UTF8.GetString($all.ToArray())).Replace('\u0026', '&').Replace('\u0027', "'")
}

if (-not $SkipPhone) {
    Write-Host "`nSearching the phone (can take a minute)..." -ForegroundColor Yellow
    $oldProgress = $ProgressPreference
    $ProgressPreference = 'SilentlyContinue'
    try {
        $hub = if ($env:OMNIHUB_URL) { $env:OMNIHUB_URL } else { 'http://127.0.0.1:5000' }
        $key = $env:OMNIHUB_AUTH_API_KEY
        if (-not $key) {
            $config = if ($env:OMNIHUB_AUTH_CONFIG) { $env:OMNIHUB_AUTH_CONFIG } else { "$env:LOCALAPPDATA\OmniHub\config\appsettings.json" }
            $key = [regex]::Match([IO.File]::ReadAllText($config), '"AuthApiKey"\s*:\s*"([^"]+)"').Groups[1].Value
        }

        # Output of earlier phone commands, by agents or typed on the phone.
        foreach ($entry in (Invoke-Hub '/api/phone/commands').commands | Where-Object { -not $_.command.Contains($packing) }) {
            Show-Matches "Hub memory: phone command from $($entry.createdAt)" "$($entry.command)`n$($entry.output)"
        }

        $devices = @((Invoke-Hub '/api/android/diagnostics/devices').devices | Where-Object connected | ForEach-Object deviceId)
        if (-not $devices) { throw 'the Omni app is not connected to the Hub' }
        foreach ($device in $devices) {
            $label = if ($devices.Count -gt 1) { "Phone $($device.Substring(0, 8))" } else { 'Phone' }

            Show-Matches "${label}: names of files and folders in the app" `
                (Read-Phone $device "find $appData /sdcard/Android/data/com.omni.sync")

            # Files screen caches, bookmarks, offline edits, downloads list, diagnostics, crash and alarm logs.
            # Saved AI chats are left out, like on the PC.
            $contents = Read-Phone $device ("cd $appData && find shared_prefs files -type f " +
                "\( -name '*.xml' -o -name '*.json' -o -name '*.jsonl' -o -name '*.log' -o -name '*.txt' \) " +
                "! -path 'files/agent-history*' -size -20000000c | " +
                "while IFS= read -r f; do printf '\n@@@ %s\n' `"`$f`"; cat `"`$f`"; done")
            $parts = [regex]::Split($contents, '(?m)^@@@ ((?:shared_prefs|files)/.+)$')
            for ($i = 1; $i -lt $parts.Count; $i += 2) { Show-Matches "${label}: $($parts[$i])" $parts[$i + 1] }

            Show-Matches "${label}: Omni's entries in the Android system log" (Read-Phone $device 'logcat -d')
        }
    } catch {
        $script:incomplete = $true
        Write-Host "  Phone search incomplete: $($_.Exception.Message)" -ForegroundColor Red
    } finally { $ProgressPreference = $oldProgress }
}
# ---------- Summary ----------
if ($script:unread) {
    Write-Host "`nCould not read:" -ForegroundColor DarkYellow
    $script:unread | ForEach-Object { Write-Host "  $_" }
}
if ($script:incomplete) { Write-Host "`nNot everything was searched: $($script:total) match(es) so far." -ForegroundColor Red }
else { Write-Host "`nDone: $($script:total) match(es)." -ForegroundColor Green }
