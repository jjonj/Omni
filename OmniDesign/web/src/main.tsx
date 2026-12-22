import React from 'react';
import { createRoot } from 'react-dom/client';
import App from './App';
import './omni.css'; // OmniUI tokens + components (synced from D:/SSDProjects/Tools/OmniUI; do not edit)
import './style.css';
createRoot(document.getElementById('root')!).render(<React.StrictMode><App/></React.StrictMode>);
