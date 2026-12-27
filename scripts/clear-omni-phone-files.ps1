<#
Permanently deletes everything inside the Omni app's private files folder on the phone:
/data/user/0/com.omni.sync/files/   (the empty folder itself stays)

  .\clear-omni-phone-files.ps1                deletes right away, without asking
  .\clear-omni-phone-files.ps1 -Device <id>   needed only if several devices are connected

Never reads or shows file names or contents, only a count of what is left. Writes no files on this PC.
Runs through the Hub's phone commands, because only the Omni app itself can access this folder.
The Omni app must be connected to the Hub.
#>
param([string]$Device)

$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$folder = '/data/user/0/com.omni.sync/files'

$hub = if ($env:OMNIHUB_URL) { $env:OMNIHUB_URL } else { 'http://127.0.0.1:5000' }
$key = $env:OMNIHUB_AUTH_API_KEY
if (-not $key) {
    $config = if ($env:OMNIHUB_AUTH_CONFIG) { $env:OMNIHUB_AUTH_CONFIG } else { "$env:LOCALAPPDATA\OmniHub\config\appsettings.json" }
    $key = [regex]::Match([IO.File]::ReadAllText($config), '"AuthApiKey"\s*:\s*"([^"]+)"').Groups[1].Value
}

function Invoke-Hub([string]$Path, $Body) {
    $request = @{ Uri = "$hub$Path"; Headers = @{ 'x-omni-api-key' = $key }; TimeoutSec = 15 }
    if ($Body) { $request.Method = 'POST'; $request.ContentType = 'application/json'; $request.Body = ($Body | ConvertTo-Json) }
    Invoke-RestMethod @request
}

# Runs one shell command inside the Omni app and returns its output.
function Invoke-Phone([string]$Command) {
    $id = (Invoke-Hub '/api/phone/commands' @{ command = "@$Device shell $Command" }).id
    $clock = [Diagnostics.Stopwatch]::StartNew()
    while ($true) {
        Start-Sleep -Milliseconds 200
        $state = Invoke-Hub "/api/phone/commands/$id"
        if ($state.status -eq 'completed') { return $state.output }
        if ($state.status -eq 'failed') { throw "The phone reported an error: $($state.output)" }
        if ($clock.Elapsed.TotalSeconds -gt 60) { throw 'The phone did not answer in time. It may still carry out the command.' }
    }
}

if (-not $Device) {
    $devices = @((Invoke-Hub '/api/android/diagnostics/devices').devices | Where-Object connected | ForEach-Object deviceId)
    if ($devices.Count -eq 0) { throw 'The Omni app is not connected to the Hub. Nothing was deleted.' }
    if ($devices.Count -gt 1) { throw "Several devices are connected. Nothing was deleted. Choose one with -Device: $($devices -join ', ')" }
    $Device = $devices[0]
}

# The running app may add new files meanwhile, which makes find report an error, so its result is
# ignored here and checked below. Errors are hidden because they would contain file names.
[void](Invoke-Phone "find $folder -mindepth 1 -delete 2>/dev/null; true")

# Counts files untouched for over a minute: those should be gone. Newer ones were written by the running app.
# The cd is needed because find -exec fails in the folder the app starts in.
$left = [int](Invoke-Phone ("cd $folder && x=`$(find . -mindepth 1 ! -type d -mmin +1 -exec echo x \; 2>/dev/null)" + ' && echo "$x" | wc -w')).Trim()

if ($left -eq 0) { Write-Host 'Done: the folder has been cleared.' -ForegroundColor Green }
else { Write-Host "$left older file(s) could not be deleted. Try running it again." -ForegroundColor Red }
