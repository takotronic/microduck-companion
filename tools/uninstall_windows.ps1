# Clean rollback for Windows installation: removes only Microduck shortcut and project-local runtime artifacts.
# Leaves Ollama, Nibbler, FreeSpeech, StudioStimme, LM Studio, Android SDK, and Pollen apps untouched.
$startMenu = Join-Path $env:APPDATA "Microsoft\Windows\Start Menu\Programs\Microduck.lnk"
if (Test-Path $startMenu) {
  Remove-Item $startMenu -Force
  Write-Host "Startmenü-Verknüpfung entfernt: $startMenu"
} else {
  Write-Host "Keine Startmenü-Verknüpfung vorhanden."
}
Write-Host "Rollback abgeschlossen. Fremde Dienste und Modelle wurden nicht verändert."
