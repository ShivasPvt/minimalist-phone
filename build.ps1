# Builds Minimal launcher without Gradle: aapt2 -> javac -> d8 -> zipalign -> apksigner.
$ErrorActionPreference = 'Stop'
$proj  = $PSScriptRoot
$sdk   = "$env:USERPROFILE\android-sdk"
$bt    = "$sdk\build-tools\android-16"
$jar   = "$sdk\platforms\android-36\android.jar"
$out   = "$proj\build"

if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force "$out\gen","$out\classes","$out\dex" | Out-Null

function Invoke-Step($exe) {
    & $exe @args
    if ($LASTEXITCODE -ne 0) { throw "failed: $exe $args" }
}

Invoke-Step "$bt\aapt2.exe" compile --dir "$proj\res" -o "$out\res.zip"
Invoke-Step "$bt\aapt2.exe" link -o "$out\unsigned.apk" -I $jar --manifest "$proj\AndroidManifest.xml" --java "$out\gen" "$out\res.zip"

$sources = @(Get-ChildItem "$proj\src","$out\gen" -Recurse -Filter *.java | ForEach-Object FullName)
Invoke-Step javac --release 17 -nowarn -classpath $jar -d "$out\classes" @sources

$classes = @(Get-ChildItem "$out\classes" -Recurse -Filter *.class | ForEach-Object FullName)
Invoke-Step "$bt\d8.bat" --release --min-api 26 --lib $jar --output "$out\dex" @classes

Push-Location "$out\dex"
Invoke-Step jar -u -M -f "$out\unsigned.apk" classes.dex
Pop-Location

Invoke-Step "$bt\zipalign.exe" -p -f 4 "$out\unsigned.apk" "$out\aligned.apk"

# Signing key: created once, kept with the project. Keep keystore\ private and backed up:
# updates to the app must be signed with the same key.
$ks   = "$proj\keystore\launcher.jks"
$pass = "$proj\keystore\password.txt"
if (-not (Test-Path $ks)) {
    New-Item -ItemType Directory -Force "$proj\keystore" | Out-Null
    $bytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $pw = [Convert]::ToBase64String($bytes) -replace '[^A-Za-z0-9]', 'x'
    [System.IO.File]::WriteAllText($pass, $pw)
    Invoke-Step keytool -genkeypair -keystore $ks -alias minimal -keyalg RSA -keysize 3072 -validity 10000 -storepass $pw -keypass $pw -dname "CN=Minimal Launcher"
}
Invoke-Step "$bt\apksigner.bat" sign --ks $ks --ks-key-alias minimal --ks-pass "file:$pass" --out "$proj\MinimalLauncher.apk" "$out\aligned.apk"
Invoke-Step "$bt\apksigner.bat" verify "$proj\MinimalLauncher.apk"
Write-Output "Built $proj\MinimalLauncher.apk"
