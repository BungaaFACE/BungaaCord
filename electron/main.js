const { app, BrowserWindow, ipcMain, dialog, Menu, session, desktopCapturer, globalShortcut, clipboard, nativeImage } = require('electron');
const path = require('path');
const { autoUpdater } = require('electron-updater');
const log = require('electron-log');
const fs = require('fs');
const os = require('os');
// electron/main.js
const { getActiveWindowProcessIds, startAudioCapture, stopAudioCapture, setExecutablesRoot } = require('application-loopback');


if (!app.isPackaged) {
    require('dotenv').config({ path: path.join(__dirname, '.env') });
} else {
    const configPath = path.join(process.resourcesPath, 'config.json');
    if (fs.existsSync(configPath)) {
        const config = JSON.parse(fs.readFileSync(configPath, 'utf8'));
        if (config.backendUrl) {
            process.env.BACKEND_URL = config.backendUrl;
        }
    }
}

// Настройка логирования
log.transports.file.level = 'info';
autoUpdater.logger = log;

let mainWindow;
let userUuid = null;
let audioCapturePids = [];
let windowScanInterval = null;
let startupUpdateCheck = true;
const guestWindows = new Map();

if (process.platform === 'win32') {
    app.setAppUserModelId(app.name)
}

if (app.isPackaged) {
    setExecutablesRoot(path.resolve(__dirname, "../", "app.asar.unpacked", "node_modules", "application-loopback", "bin"))
}

// Функция для получения пути к файлу с UUID
function getUserUuidFilePath() {
    const userDataPath = app.getPath('userData');
    return path.join(userDataPath, 'user_uuid.json');
}

// Функция для загрузки UUID из файла
function loadUserUuid() {
    try {
        const filePath = getUserUuidFilePath();
        if (fs.existsSync(filePath)) {
            const data = JSON.parse(fs.readFileSync(filePath, 'utf8'));
            return data.uuid;
        }
    } catch (error) {
        log.error('Ошибка загрузки UUID:', error);
    }
    return null;
}

// Функция для сохранения UUID в файл
function saveUserUuid(uuid) {
    try {
        const filePath = getUserUuidFilePath();
        const data = { uuid: uuid };
        fs.writeFileSync(filePath, JSON.stringify(data, null, 2));
        log.info(`UUID сохранен: ${uuid}`);
    } catch (error) {
        log.error('Ошибка сохранения UUID:', error);
    }
}

// Функция для запроса UUID пользователя
async function requestUserUuid() {
    return new Promise((resolve) => {
        const { BrowserWindow } = require('electron');
        
        // Создаем временное окно для ввода UUID
        const inputWindow = new BrowserWindow({
            width: 1280,
            height: 800,
            modal: true,
            parent: mainWindow,
            show: false,
            frame: true,
            resizable: false,
            title: 'Пожалуйста введите ваш UUID',
            webPreferences: {
                nodeIntegration: true,
                contextIsolation: false
            }
        });

        inputWindow.loadFile(path.join(__dirname, 'build', 'input.html'));

        inputWindow.once('ready-to-show', () => {
            inputWindow.show();
        });

        // Обработка результата
        inputWindow.webContents.on('did-finish-load', () => {
            inputWindow.webContents.send('show-input-dialog');
        });

        ipcMain.once('user-uuid-input', (event, uuid) => {
            inputWindow.close();
            if (uuid && uuid.trim()) {
                saveUserUuid(uuid.trim());
                resolve(uuid.trim());
            } else {
                app.quit();
                resolve(null);
            }
        });

        inputWindow.on('closed', () => {
            resolve(null);
        });
    });
}

async function createWindow() {
    // Загружаем UUID пользователя
    userUuid = loadUserUuid();
    
    // Если UUID не найден, запрашиваем его
    if (!userUuid) {
        userUuid = await requestUserUuid();
        if (!userUuid) {
            return; // Пользователь отменил ввод
        }
    }

    // Создание окна браузера
    mainWindow = new BrowserWindow({
        width: 1200,
        height: 800,
        minWidth: 800,
        minHeight: 600,
        icon: path.join(__dirname, 'build', 'icon.ico'),
        title: 'BungaaCord Desktop',
        webPreferences: {
            nodeIntegration: false,
            contextIsolation: true,
            enableRemoteModule: false,
            preload: path.join(__dirname, 'preload.js')
        },
        show: false, // Скрыть окно до полной загрузки
        frame: true, // Показать стандартную рамку окна
        titleBarStyle: 'default',
        backgroundColor: '#2c2f33'
    });
    
    const frontendPath = getFrontendTemplatesPath();

    const indexPath = path.join(frontendPath, 'index.html'); // или как называется ваш главный файл

    mainWindow.loadFile(indexPath, {
        query: {
            "user": userUuid
        }
    });

    // Показать окно после полной загрузки
    mainWindow.once('ready-to-show', () => {
        mainWindow.show();
        emitMainWindowState();
    });

    if (process.env.DEV_MODE) {
        mainWindow.webContents.toggleDevTools();
    }

    // Обработка ошибок загрузки
    mainWindow.webContents.on('did-fail-load', (event, errorCode, errorDescription, validatedURL) => {
        console.error('Ошибка загрузки страницы:', errorDescription);
        // Показываем страницу с ошибкой, передавая параметры
        const errorParams = new URLSearchParams({
            error: errorDescription,
            server: validatedURL,
            user: userUuid
        });
        mainWindow.loadURL(`file://${path.join(__dirname, 'build', 'error.html')}?${errorParams.toString()}`);
    });

    attachWindowOpenHandler(mainWindow);

    // Обработка закрытия окна
    mainWindow.on('closed', () => {
        mainWindow = null;
        closeGuestWindows();
    });
    ['focus', 'blur', 'minimize', 'restore', 'show', 'hide'].forEach((eventName) => {
        mainWindow.on(eventName, emitMainWindowState);
    });

    // Создание меню
    createMenu();
}

function getMainWindowState() {
    const open = Boolean(mainWindow && !mainWindow.isDestroyed() && mainWindow.isVisible() && !mainWindow.isMinimized());
    return {
        open,
        focused: Boolean(open && mainWindow.isFocused()),
    };
}

function emitMainWindowState() {
    if (!mainWindow || mainWindow.isDestroyed()) {
        return;
    }
    mainWindow.webContents.send('window-state', getMainWindowState());
}

function getWindowFromEvent(event) {
    return BrowserWindow.fromWebContents(event.sender) || mainWindow;
}

function getFocusedAppWindow() {
    return BrowserWindow.getFocusedWindow() || mainWindow;
}

function closeGuestWindows() {
    for (const guestWindow of guestWindows.values()) {
        if (guestWindow && !guestWindow.isDestroyed()) {
            guestWindow.close();
        }
    }
    guestWindows.clear();
}

function attachWindowOpenHandler(win) {
    win.webContents.setWindowOpenHandler(({ url }) => {
        try {
            const parsed = new URL(url);
            const targetUuid = parsed.searchParams.get('user');
            if (targetUuid && parsed.pathname.toLowerCase().endsWith('index.html')) {
                openUserWindow(targetUuid);
            }
        } catch (error) {
            log.error('Не удалось открыть дополнительное окно:', error);
        }
        return { action: 'deny' };
    });
}

function openUserWindow(targetUuid) {
    const uuid = String(targetUuid || '').trim();
    if (!uuid) {
        return false;
    }

    const existing = guestWindows.get(uuid);
    if (existing && !existing.isDestroyed()) {
        if (existing.isMinimized()) {
            existing.restore();
        }
        existing.focus();
        return true;
    }

    const guestWindow = new BrowserWindow({
        width: 1200,
        height: 800,
        minWidth: 800,
        minHeight: 600,
        icon: path.join(__dirname, 'build', 'icon.ico'),
        title: 'BungaaCord Desktop',
        webPreferences: {
            nodeIntegration: false,
            contextIsolation: true,
            enableRemoteModule: false,
            preload: path.join(__dirname, 'preload.js'),
            // Отдельная сессия: localStorage гостя не пересекается с настройками админа
            partition: `guest-${uuid}`
        },
        show: false,
        frame: true,
        titleBarStyle: 'default',
        backgroundColor: '#2c2f33'
    });

    guestWindow.loadFile(path.join(getFrontendTemplatesPath(), 'index.html'), {
        query: {
            user: uuid
        }
    });

    if (mainWindow && !mainWindow.isDestroyed()) {
        const [mainX, mainY] = mainWindow.getPosition();
        guestWindow.setPosition(mainX + 40, mainY + 40);
    }

    guestWindow.once('ready-to-show', () => {
        guestWindow.show();
    });

    attachWindowOpenHandler(guestWindow);

    guestWindow.webContents.on('did-fail-load', (event, errorCode, errorDescription, validatedURL) => {
        if (errorCode === -3) {
            return;
        }
        console.error('Ошибка загрузки страницы:', errorDescription);
        const errorParams = new URLSearchParams({
            error: errorDescription,
            server: validatedURL,
            user: uuid
        });
        guestWindow.loadURL(`file://${path.join(__dirname, 'build', 'error.html')}?${errorParams.toString()}`);
    });

    guestWindow.on('closed', () => {
        if (guestWindows.get(uuid) === guestWindow) {
            guestWindows.delete(uuid);
        }
    });

    guestWindows.set(uuid, guestWindow);
    return true;
}

function getFrontendTemplatesPath() {
    return app.isPackaged
        ? path.join(process.resourcesPath, 'templates')
        : path.resolve(__dirname, '..', 'frontend', 'templates');
}

function openChatPage() {
    if (!mainWindow || !userUuid) {
        return;
    }

    mainWindow.loadFile(path.join(getFrontendTemplatesPath(), 'index.html'), {
        query: {
            user: userUuid
        }
    });
}

function openAdminPanel() {
    if (!mainWindow || !userUuid) {
        return;
    }

    mainWindow.loadFile(path.join(getFrontendTemplatesPath(), 'admin.html'), {
        query: {
            user: userUuid
        }
    });
}

function createMenu() {
    const template = [
        {
            label: 'Файл',
            submenu: [
                {
                    label: 'Перезапустить',
                    accelerator: 'CmdOrCtrl+R',
                    click: () => {
                        const win = getFocusedAppWindow();
                        if (win) {
                            win.reload();
                        }
                    }
                },
                {
                    type: 'separator'
                },
                {
                    label: 'Изменить UUID',
                    click: async () => {
                        const newUuid = await requestUserUuid();
                        if (newUuid && mainWindow) {
                            userUuid = newUuid;
                            const frontendPath = app.isPackaged
                                ? path.join(process.resourcesPath, 'templates') 
                                : path.resolve(__dirname, '..', 'frontend', 'templates');

                            const indexPath = path.join(frontendPath, 'index.html');

                            mainWindow.loadFile(indexPath, {
                                query: {
                                    "user": newUuid
                                }
                            });
                        }
                    }
                },
                {
                    type: 'separator'
                },
                {
                    label: 'Закрыть',
                    accelerator: process.platform === 'darwin' ? 'Cmd+Q' : 'Ctrl+Q',
                    click: () => {
                        app.quit();
                    }
                }
            ]
        },
        {
            label: 'Вид',
            submenu: [
                {
                    label: 'Перезагрузить',
                    accelerator: 'F5',
                    click: () => {
                        const win = getFocusedAppWindow();
                        if (win) {
                            win.reload();
                        }
                    }
                },
                {
                    type: 'separator'
                },
                {
                    label: 'Полноэкранный режим',
                    accelerator: process.platform === 'darwin' ? 'Ctrl+Cmd+F' : 'F11',
                    click: () => {
                        const win = getFocusedAppWindow();
                        if (win) {
                            win.setFullScreen(!win.isFullScreen());
                        }
                    }
                },
                {
                    label: 'Режим разработчика',
                    accelerator: process.platform === 'darwin' ? 'Alt+Cmd+I' : 'Ctrl+Shift+I',
                    click: () => {
                        const win = getFocusedAppWindow();
                        if (win) {
                            win.webContents.toggleDevTools();
                        }
                    }
                },
                {
                    type: 'separator'
                },
                {
                    label: 'Админ-панель',
                    click: () => {
                        openAdminPanel();
                    }
                },
                {
                    label: 'Вернуться в чат',
                    click: () => {
                        openChatPage();
                    }
                }
            ]
        },
        {
            label: 'Справка',
            submenu: [
                {
                    label: 'О приложении',
                    click: () => {
                        dialog.showMessageBox(mainWindow, {
                            type: 'info',
                            title: 'О BungaaCord Desktop',
                            message: 'BungaaCord Desktop',
                            detail: `Версия: ${app.getVersion()}\n\nДесктопный клиент для голосового чата BungaaCord`
                        });
                    }
                },
                {
                    label: 'Проверить обновления',
                    click: () => {
                        checkForUpdates();
                    }
                }
            ]
        }
    ];

    const menu = Menu.buildFromTemplate(template);
    Menu.setApplicationMenu(menu);
}

// IPC обработчики
ipcMain.on('get-app-version', (event) => {
    event.reply('get-app-version', app.getVersion());
});

ipcMain.on('get-user-uuid', (event) => {
    event.reply('get-user-uuid', userUuid);
});

ipcMain.handle('get-window-state', async () => getMainWindowState());

ipcMain.handle('copy-image-png', async (event, bytes) => {
    const image = nativeImage.createFromBuffer(Buffer.from(bytes));
    if (image.isEmpty()) {
        throw new Error('Не удалось подготовить картинку');
    }
    clipboard.writeImage(image);
    return true;
});

ipcMain.handle('open-user-window', async (event, uuid) => {
    return openUserWindow(uuid);
});

ipcMain.on('show-message-box', async (event, options) => {
    const result = await dialog.showMessageBox(getWindowFromEvent(event), options);
    event.reply('show-message-box-result', result);
});

ipcMain.on('show-error-dialog', async (event, title, content) => {
    const result = await dialog.showMessageBox(getWindowFromEvent(event), {
        type: 'error',
        title: title,
        message: title,
        detail: content
    });
    event.reply('show-error-dialog-result', result);
});

function checkForUpdates() {
    autoUpdater.checkForUpdatesAndNotify();
}

autoUpdater.on('checking-for-update', () => {
    console.log('Проверка обновлений...');
});

autoUpdater.on('update-available', (info) => {
    console.log('Доступно обновление:', info.version);
    dialog.showMessageBox(mainWindow, {
        type: 'info',
        title: 'Доступно обновление',
        message: 'Доступно обновление BungaaCord Desktop',
        detail: `Версия ${info.version} доступна для загрузки. Приложение будет обновлено автоматически.`,
        buttons: ['OK']
    });
});

autoUpdater.on('update-not-available', (info) => {
    console.log('Обновления не доступны');
    if (!startupUpdateCheck) {
        dialog.showMessageBox(mainWindow, {
            type: 'info',
            title: 'Обновления не найдены',
            message: 'У вас установлена последняя версия приложения',
            buttons: ['OK']
        });
    } else {
        startupUpdateCheck = false;
    }
});

autoUpdater.on('error', (err) => {
    console.error('Ошибка обновления:', err);
    dialog.showMessageBox(mainWindow, {
        type: 'error',
        title: 'Ошибка обновления',
        message: 'Произошла ошибка при проверке обновлений',
        detail: err.toString(),
        buttons: ['OK']
    });
});

autoUpdater.on('download-progress', (progressObj) => {
    let log_message = "Скачивание обновления: " + progressObj.percent + "%";
    console.log(log_message);
    if (mainWindow) {
        mainWindow.setProgressBar(progressObj.percent / 100); // Expects 0.0 to 1.0
    }
});

autoUpdater.on('update-downloaded', (info) => {
    console.log('Обновление скачано');
    if (mainWindow) {
        mainWindow.setProgressBar(-1); // Removes progress bar
    }
    dialog.showMessageBox(mainWindow, {
        type: 'info',
        title: 'Обновление готово',
        message: 'Обновление BungaaCord Desktop готово к установке',
        detail: 'Приложение будет перезапущено для установки обновления.',
        buttons: ['Обновить сейчас', 'Позже']
    }).then((result) => {
        if (result.response === 0) {
            setImmediate(() => {
                app.removeAllListeners('window-all-closed');
                if (mainWindow) {
                    mainWindow.close();

                    setTimeout(() => {
                        if (mainWindow && !mainWindow.isDestroyed()) {
                            mainWindow.destroy();
                        }
                    }, 500);
                }
                autoUpdater.quitAndInstall(false, true);   // isSilent=false, forceRunAfter=true
            })
        }
    });
});


ipcMain.handle('get-screen-sources', async (event) => {
    const sources = await desktopCapturer.getSources({
        types: ['window', 'screen'],
        thumbnailSize: { width: 320, height: 180 } // Уменьшаем размер для ускорения
    });
    
    return sources
});

ipcMain.handle('start-audio-capture', async (event, target_handle) => {
    try {
        const target_pids = [];
        // Останавливаем предыдущие захваты и сканирование
        stopAllAudioCaptures();

        const windows = await getActiveWindowProcessIds();
        // System Audio
        if (!target_handle) {
            const render_window_pid = process.pid.toString();
            // add all except app window
            windows.forEach((win) => {
                if (win.processId !== render_window_pid) {
                    target_pids.push(win.processId);
                    console.log(`${win.processId} - ${win.title}`);
                }
            });
        // Specific window
        } else {
            for (const win of windows) {
                if (win.hwnd === target_handle) {
                    target_pids.push(win.processId);
                    console.log(`${win.processId} - ${win.title}`);
                    break;
                }
            }
        }

        for (const pid of target_pids) {
            try {
                if (!audioCapturePids.includes(pid)) {
                    const capturePid = startAudioCapture(pid, {
                        onData: (chunk) => {
                            // Отправляем данные в рендер-процесс
                            if (event.sender) {
                                event.sender.send('audio-data', {
                                    pid: pid,
                                    data: Array.from(chunk), // Преобразуем Uint8Array в массив для сериализации
                                    timestamp: Date.now()
                                });
                            }
                        },
                        onError: (error) => {
                            console.error(`Ошибка аудио захвата для PID ${pid}:`, error);
                            if (event.sender) {
                                event.sender.send('audio-error', {
                                    pid: pid,
                                    error: error.message
                                });
                            }
                        }
                    });
                    if (capturePid) {
                        audioCapturePids.push(capturePid)
                    }
                    console.log(`Аудио захват запущен для PID: ${pid}`)
                }
            } catch (error) {
                console.error(`Не удалось запустить аудио захват для PID ${pid}:`, error);
            }
        };
        // Если target_handle не указан, запускаем сканирование новых окон
        if (!target_handle) {
            scanForNewWindows();
            console.log('Запущено сканирование новых окон');
        }

        return {
            success: true,
            message: `Аудио захват запущен для ${audioCapturePids.length} процессов`,
            successfulPids: audioCapturePids,
            failedPids: target_pids.filter(pid => !audioCapturePids.includes(pid))
        };
    } catch (error) {
        console.error('Ошибка при получении аудио источников:', error);
        return {
            success: false,
            error: error.message,
            successfulPids: [],
            // failedPids: target_pids
        };
    }
});

// Функция для сканирования новых окон
function scanForNewWindows() {
    if (windowScanInterval) {
        clearInterval(windowScanInterval);
        windowScanInterval = null;
    }

    const scan = async () => {
        try {
            const windows = await getActiveWindowProcessIds();
            const render_window_pid = process.pid.toString();
            
            for (const win of windows) {
                // Пропускаем текущее окно приложения и уже записываемые окна
                if (win.processId === render_window_pid || audioCapturePids.includes(win.processId)) {
                    continue;
                }
                
                // Если нашли новое окно, начинаем запись
                console.log(`Найдено новое окно: ${win.processId} - ${win.title}`);
                try {
                    const capturePid = startAudioCapture(win.processId, {
                        onData: (chunk) => {
                            // Отправляем данные в рендер-процесс
                            if (BrowserWindow.getAllWindows().length > 0) {
                                BrowserWindow.getAllWindows()[0].webContents.send('audio-data', {
                                    pid: win.processId,
                                    data: Array.from(chunk),
                                    timestamp: Date.now()
                                });
                            }
                        },
                        onError: (error) => {
                            console.error(`Ошибка аудио захвата для PID ${win.processId}:`, error);
                            if (BrowserWindow.getAllWindows().length > 0) {
                                BrowserWindow.getAllWindows()[0].webContents.send('audio-error', {
                                    pid: win.processId,
                                    error: error.message
                                });
                            }
                        }
                    });
                    
                    if (capturePid) {
                        audioCapturePids.push(capturePid);
                        console.log(`Аудио захват запущен для нового окна PID: ${win.processId}`);
                    }
                } catch (error) {
                    console.error(`Не удалось запустить аудио захват для нового окна PID ${win.processId}:`, error);
                }
            }
        } catch (error) {
            console.error('Ошибка при сканировании новых окон:', error);
        }
    };

    // Запускаем сканирование немедленно и затем каждые 2 секунды
    scan();
    windowScanInterval = setInterval(scan, 2000);
}

// Функция для остановки сканирования новых окон
function stopWindowScan() {
    if (windowScanInterval) {
        clearInterval(windowScanInterval);
        windowScanInterval = null;
        console.log('Сканирование новых окон остановлено');
    }
}

// Функция для полной очистки всех аудио захватов и остановки сканирования
function stopAllAudioCaptures() {
    stopWindowScan();
    console.log('Полная остановка всех аудио захватов...');
    Object.values(audioCapturePids).forEach(capturePID => {
        stopAudioCapture(capturePID);
    });
    audioCapturePids = [];
}

// Обработчик для остановки аудио захвата
ipcMain.handle('stop-audio-capture', async (event) => {
    try {
        console.log('Остановка аудио захвата...');
        const stoppedPids = [...audioCapturePids]; // Сохраняем копию для ответа до очистки
        stopAllAudioCaptures();
        
        return {
            success: true,
            message: `Аудио захват остановлен для ${stoppedPids.length} процессов`,
            stoppedPids: stoppedPids
        };
        
    } catch (error) {
        console.error('Ошибка при остановке аудио захвата:', error);
        return {
            success: false,
            error: error.message,
            stoppedPids: []
        };
    }
});


// События приложения
app.whenReady().then(async () => {
    await createWindow();
    registerGlobalShortcuts();
    checkForUpdates();

    app.on('activate', async () => {
        if (BrowserWindow.getAllWindows().length === 0) {
            await createWindow();
        }
    });
});

app.on('window-all-closed', () => {
    if (process.platform !== 'darwin') {
        app.quit();
    }
});

app.on('before-quit', () => {
    // Здесь можно добавить очистку ресурсов
});


// Настройка горячих клавиш
function registerGlobalShortcuts() {
    // PageDown - переключение кнопки микрофона
    globalShortcut.register('PageDown', () => {
        console.log('Нажата PageDown - переключение микрофона');
        const win = getFocusedAppWindow();
        if (win) {
            win.webContents.executeJavaScript('switchMuteButton();');
        }
    });

    // PageUp - переключение кнопки заглушки звука
    globalShortcut.register('PageUp', () => {
        console.log('Нажата PageUp - переключение заглушки звука');
        const win = getFocusedAppWindow();
        if (win) {
            win.webContents.executeJavaScript('switchMuteAllButton();');
        }
    });

    console.log('Глобальные горячие клавиши зарегистрированы');
}

app.on('will-quit', () => {
  globalShortcut.unregisterAll()
})

// Обработка неожиданных ошибок
process.on('uncaughtException', (error) => {
    console.error('Необработанная ошибка:', error);
    log.error('Необработанная ошибка:', error);
    
    if (mainWindow) {
        dialog.showErrorBox('Критическая ошибка', 'Произошла критическая ошибка. Приложение будет перезапущено.');
        app.relaunch();
        app.exit(1);
    }
});

process.on('unhandledRejection', (reason, promise) => {
    console.error('Необработанный Promise отклонение:', reason);
    log.error('Необработанный Promise отклонение:', reason);
});