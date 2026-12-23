# release.ps1
Write-Host "========================================" -ForegroundColor Cyan
Write-Host "BungaaCord Desktop - Сборка с публикацией"
Write-Host "========================================" -ForegroundColor Cyan
Write-Host ""

# Загрузка переменных из .env.prod
if (Test-Path ".env.build") {
    Get-Content ".env.build" | ForEach-Object {
        if ($_ -match "^\s*([^=]+)=(.*)") {
            [Environment]::SetEnvironmentVariable($matches[1], $matches[2], "Process")
        }
    }
}

$GH_TOKEN = [Environment]::GetEnvironmentVariable("GH_TOKEN")
if (-not $GH_TOKEN) {
    Write-Host "Ошибка: GH_TOKEN не найден в .env.build" -ForegroundColor Red
    exit 1
}
Write-Host "GH_TOKEN Found!"
$BACKEND_URL = [Environment]::GetEnvironmentVariable("BACKEND_URL")
if (-not $BACKEND_URL) {
    Write-Host "Ошибка: BACKEND_URL не найден в .env.build" -ForegroundColor Red
    exit 1
}
Write-Host "BACKEND_URL Found!"
# Установка зависимостей
npm install
Write-Host "npm install success"

# Сборка с публикацией
$env:GH_TOKEN = $GH_TOKEN

# Создание config.json с BACKEND_URL для собранного приложения
Write-Host "Создание config.json с BACKEND_URL = $BACKEND_URL" -ForegroundColor Green
$configContent = "{`"backendUrl`": `"$BACKEND_URL`"}"
Set-Content "config.json" $configContent

npm run build-and-publish

# Удаление временного config.json
Remove-Item "config.json" -Force -ErrorAction SilentlyContinue

Write-Host ""
Write-Host "Сборка и публикация завершены успешно!" -ForegroundColor Green