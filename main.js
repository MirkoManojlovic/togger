import './app-config.js'
import './style.css'
import './apexcharts-bridge.js'
import '@linkOutputDir/main.js'

import {open} from '@tauri-apps/plugin-shell';
import {invoke} from '@tauri-apps/api/core';
import {listen} from '@tauri-apps/api/event';
import {check} from '@tauri-apps/plugin-updater';
import {relaunch} from '@tauri-apps/plugin-process';
import {open as openDialog} from '@tauri-apps/plugin-dialog';

// the Scala.js UI picks the import/export directories through this; resolves to null when the dialog is cancelled.
// Registered in every Tauri window (also `tauri dev`, which runs the web frontend), never in a plain browser
if (window.__TAURI_INTERNALS__) {
  window.tgDirectoryPicker = {
    pick: async (current) => {
      const picked = await openDialog({directory: true, multiple: false, defaultPath: current || undefined})
      return typeof picked === "string" ? picked : null
    }
  }
}

// The Scala.js status page controls the backend and the MCP server through this. The Rust side (processes.rs) owns the
// processes, starts them at launch, checks them every minute and stops them when the app exits. `app` is "backend" or
// "mcp"; without it the call is for both. Every call answers the status of both apps.
if (window.__TAURI_INTERNALS__) {
  window.tgBackend = {
    status: () => invoke('backend_status'),
    start: (app) => invoke('backend_start', {app: app || null}),
    stop: (app) => invoke('backend_stop', {app: app || null}),
    restart: (app) => invoke('backend_restart', {app: app || null})
  }
}

// The Scala.js status page reads the log files in ~/togger/logs through this (logs.rs), so it works while the backend is
// down. list() answers [{name, kind: backend|mcp|archive, startedAt (local yyyy-MM-ddTHH:mm:ss), sizeBytes}], newest
// first; read(name) answers {lines, truncated} with the last maxLines lines (default 500) of a backend or mcp log.
if (window.__TAURI_INTERNALS__) {
  window.tgLogs = {
    list: () => invoke('logs_list'),
    read: (name, maxLines) => invoke('logs_read', {name, maxLines: maxLines || null})
  }
}

// The Scala.js settings page reads and writes the settings that Rust keeps (settings.rs, closeToTray: closing the window
// hides it to the tray) through this; both calls answer {closeToTray}. onSync(callback) and onOpenStatus(callback) run the
// callback when "Sync now", "Backend status", "Team daily" or "Slacker" is chosen in the tray menu (tray.rs); all answer a
// function that stops listening. onOpenStatus, onOpenTeamDaily and onOpenSlacker are the same shape as onSync.
const onTrayEvent = (event, callback) => {
  const unlisten = listen(event, () => callback())
  return () => unlisten.then(stop => stop())
}

if (window.__TAURI_INTERNALS__) {
  window.tgDesktop = {
    getSettings: () => invoke('desktop_settings_get'),
    setSettings: (settings) => invoke('desktop_settings_set', {new: settings}),
    onSync: (callback) => onTrayEvent('tray-sync', callback),
    onOpenStatus: (callback) => onTrayEvent('tray-open-status', callback),
    onOpenTeamDaily: (callback) => onTrayEvent('tray-open-team-daily', callback),
    onOpenSlacker: (callback) => onTrayEvent('tray-open-slacker', callback)
  }
}

if (appConfig.isDesktopMode === "true") {
  // a webview does not hand links to the browser of the system, so web links that ask for a new tab are opened there
  document.addEventListener('click', event => {
    const link = event.target instanceof Element ? event.target.closest('a[target="_blank"]') : null
    if (link && /^https?:\/\//i.test(link.href)) {
      event.preventDefault()
      open(link.href).catch(error => console.log('Error:', error))
    }
  })

  // the Scala.js UI drives updates through this. The update is downloaded and verified first, so a failing download
  // leaves the app as it was; the sidecars are stopped only for the install because they lock the app files.
  let pendingUpdate = null
  window.tgUpdater = {
    check: async () => {
      pendingUpdate = await check()
      return pendingUpdate ? {version: pendingUpdate.version, notes: pendingUpdate.body || ""} : null
    },
    // onEvent gets {phase, downloaded, total}: phase is downloading, stopping, installing or restarting; downloaded and
    // total are bytes (total is undefined when the server sends no content length)
    install: async (onEvent) => {
      if (!pendingUpdate) throw new Error("No update has been checked")
      const report = (phase, downloaded, total) => onEvent && onEvent({phase, downloaded, total})
      let downloaded = 0
      let total
      report("downloading", downloaded, total)
      await pendingUpdate.download(event => {
        if (event.event === 'Started') total = event.data.contentLength
        if (event.event === 'Progress') downloaded += event.data.chunkLength
        report("downloading", downloaded, total)
      })
      try {
        report("stopping", downloaded, total)
        await invoke('backend_stop', {app: null})
        report("installing", downloaded, total)
        await pendingUpdate.install()
      } catch (error) {
        await invoke('backend_start', {app: null}).catch(startError => console.log('Error:', startError))
        throw error
      }
      report("restarting", downloaded, total)
      await relaunch()
    }
  }
}
