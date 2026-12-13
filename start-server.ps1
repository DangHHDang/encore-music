# Serves EncoreMusic.apk, the to_phone folder and YouTube to the BlackBerry, over the USB cable or the home Wi-Fi.
# The server listens on every network; this only looks up the addresses to show. The phone gives the laptop a new
# 169.254.x.x address on each USB connection, and the router may change the Wi-Fi one: Encore finds the laptop
# either way (it remembers the laptop's Wi-Fi addresses and searches the home network when they change).
# Usage: powershell -ExecutionPolicy Bypass -File start-server.ps1
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [Text.Encoding]::UTF8

$usb = $null
$adapter = Get-NetAdapter | Where-Object { $_.InterfaceDescription -match 'BlackBerry' -and $_.Status -eq 'Up' } |
    Select-Object -First 1
if ($adapter) {
    $usb = Get-NetIPAddress -InterfaceIndex $adapter.ifIndex -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object { $_.IPAddress -like '169.254.*' } | Select-Object -First 1 -ExpandProperty IPAddress
}
$wifi = Get-NetIPConfiguration | Where-Object { $_.NetAdapter.Status -eq 'Up' -and $_.IPv4DefaultGateway } |
    ForEach-Object { $_.IPv4Address.IPAddress } | Where-Object { $_ -notlike '169.254.*' }
New-Item -ItemType Directory -Force "$PSScriptRoot\to_phone" | Out-Null

Write-Host ''
if ($usb) {
    Write-Host "Qua cáp USB:    trên BlackBerry, mở trình duyệt vào  http://${usb}:8000"
} else {
    Write-Host 'Chưa thấy BlackBerry cắm cáp USB (vẫn dùng được qua Wi-Fi).'
}
foreach ($ip in $wifi) {
    Write-Host "Qua Wi-Fi nhà:  http://${ip}:8000   (máy và laptop cùng một Wi-Fi)"
}
Write-Host "Chép nhạc cần chuyển vào:       $PSScriptRoot\to_phone"
Write-Host 'Bấm Ctrl+C để dừng.'
Write-Host ''
& python -I -u "$PSScriptRoot\tools\serve.py" 0.0.0.0 8000 "$PSScriptRoot\build\EncoreMusic.apk" "$PSScriptRoot\to_phone"
