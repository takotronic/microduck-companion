# Creates a clean Windows Start Menu shortcut for Microduck without modifying PATH or global services.
$root = Split-Path -Parent $PSScriptRoot
$target = Join-Path $root "Start-Microduck.cmd"
$startMenu = Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs\Microduck.lnk"
$wsh = New-Object -ComObject WScript.Shell
$sc = $wsh.CreateShortcut($startMenu)
$sc.TargetPath = $target
$sc.WorkingDirectory = $root
$sc.Description = "Microduck Persönliches KI-Haustier (Lokal)"
$sc.Save()
Write-Host "Verknüpfung erstellt: $startMenu"
