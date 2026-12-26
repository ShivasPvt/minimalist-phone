# Restores apps removed by the debloat (they were removed for user 0 only, the system copy stays).
# Usage:  .\restore.ps1                 -> restore everything in removed-packages.txt
#         .\restore.ps1 com.heytap.cloud -> restore one package
param([string[]]$Packages)
$adb = "$env:USERPROFILE\platform-tools\adb.exe"
if (-not $Packages) {
    $Packages = Get-Content "$PSScriptRoot\removed-packages.txt" | Where-Object { $_ -and -not $_.StartsWith('#') }
}
# Game Center was disabled (not uninstalled), so re-enable it too.
if ($Packages -contains 'com.nearme.gamecenter') { & $adb shell pm enable --user 0 com.nearme.gamecenter }
foreach ($p in $Packages) {
    $r = & $adb shell cmd package install-existing --user 0 $p 2>&1
    "{0,-45} {1}" -f $p, ($r -join ' ')
}
