import { app, BrowserWindow, ipcMain, shell } from 'electron'
import * as path from 'path'
import { Discovery, DiscoveredDevice } from './discovery'
import { XpairClient, DEFAULT_PORT } from './client'

let win: BrowserWindow | null = null
let client: XpairClient | null = null
const discovery = new Discovery()

function send(channel: string, ...args: unknown[]): void {
  if (win && !win.isDestroyed()) win.webContents.send(channel, ...args)
}

function createWindow(): void {
  win = new BrowserWindow({
    width: 1180,
    height: 820,
    minWidth: 900,
    minHeight: 620,
    backgroundColor: '#F4F6FA',
    title: 'XPAIR',
    autoHideMenuBar: true,
    show: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false
    }
  })

  win.once('ready-to-show', () => win?.show())

  const devUrl = process.env.VITE_DEV_SERVER_URL
  if (devUrl) {
    void win.loadURL(devUrl)
  } else {
    void win.loadFile(path.join(__dirname, '../dist/index.html'))
  }

  win.webContents.setWindowOpenHandler(({ url }) => {
    void shell.openExternal(url)
    return { action: 'deny' }
  })
}

function ensureClient(): XpairClient {
  if (client) return client
  client = new XpairClient(app.getPath('userData'))

  client.on('peer', (peer: { id: string; name: string }) => send('peer', peer))
  client.on('ready', (peer: { id: string; name: string }) => {
    send('status', { state: 'connected', message: `Connected to ${peer.name}`, peer })
  })
  client.on('paired', (name: string) => send('paired', name))
  client.on('config', (cfg: unknown) => send('config', cfg))
  client.on('frame', (data: Buffer, key: boolean) => send('frame', data, key))
  client.on('state', (state: unknown) => send('state', state))
  client.on('error', (message: string) => send('error', message))
  client.on('closed', () => send('closed'))
  return client
}

app.whenReady().then(() => {
  discovery.onUpdate = (devices: DiscoveredDevice[]) => send('devices', devices)
  discovery.start()

  ipcMain.on('discovery:start', () => {
    discovery.start()
    send('devices', discovery.list())
  })

  ipcMain.on('connect', (_e, args: { host: string; port?: number }) => {
    const c = ensureClient()
    send('status', { state: 'connecting', message: `Connecting to ${args.host}...` })
    c.connect(args.host, args.port ?? DEFAULT_PORT)
  })

  ipcMain.on('disconnect', () => {
    client?.disconnect()
  })

  ipcMain.on('input', (_e, payload: Record<string, unknown>) => {
    client?.sendInput(payload)
  })

  ipcMain.on('keyframe', () => client?.requestKeyframe())

  ipcMain.handle('app:info', () => ({ version: app.getVersion() }))

  createWindow()

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow()
  })

  if (app.isPackaged) {
    void (async () => {
      try {
        const { autoUpdater } = await import('electron-updater')
        autoUpdater.on('update-available', (info) => send('update-available', info.version))
        autoUpdater.on('update-downloaded', (info) => send('update-ready', info.version))
        await autoUpdater.checkForUpdatesAndNotify()
      } catch {
        // updates are best effort and must never block the app
      }
    })()
  }
})

app.on('window-all-closed', () => {
  discovery.stop()
  client?.disconnect()
  if (process.platform !== 'darwin') app.quit()
})
