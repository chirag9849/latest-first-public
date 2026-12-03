# Builds the helper apps listed in rollout.txt (one per line) into ..\apk\fam\. Toolchain in TOOLS (below).
$w = Split-Path -Parent $PSScriptRoot
$proj = "$w\LatestFirst"
# Settings come from kit\local.env (git-ignored, see local.env.example): TOOLS and AAPT2. Env vars win.
$cfg = @{}
if (Test-Path "$PSScriptRoot\local.env") { Get-Content "$PSScriptRoot\local.env" | ForEach-Object { if ($_ -match '^\s*(\w+)\s*=\s*"?([^"#]*)"?') { $cfg[$matches[1]] = $matches[2].Trim() } } }
$tools = if ($env:TOOLS) { $env:TOOLS } else { $cfg['TOOLS'] }
$aapt2 = if ($env:AAPT2) { $env:AAPT2 } else { $cfg['AAPT2'] }
$aaptArg = if ($aapt2) { "-Pandroid.aapt2FromMavenOverride=`"$aapt2`"" } else { "" }
$env:JAVA_HOME = "$tools\jdk21"
$env:ANDROID_HOME = "$tools\sdk"
$env:GRADLE_USER_HOME = "$tools\gradle-home"
$g = (Get-ChildItem "$tools\gradle" -Recurse -Filter gradle.bat | Select-Object -First 1).FullName
Set-Location $proj
New-Item -ItemType Directory -Force "$w\apk\fam" | Out-Null
$flavors = Get-Content "$PSScriptRoot\rollout.txt" | Where-Object { $_.Trim() }
$batch = 36
for ($i = 0; $i -lt $flavors.Count; $i += $batch) {
    $part = $flavors[$i..([Math]::Min($i + $batch, $flavors.Count) - 1)]
    $tasks = $part | ForEach-Object { ":proxy:assemble" + $_.Substring(0, 1).ToUpper() + $_.Substring(1) + "Debug" }
    Write-Output "batch $i : $($part.Count) flavors"
    cmd /c "`"$g`" $($tasks -join ' ') $aaptArg --offline -q 2>&1" | Where-Object { $_ -notmatch 'deprecat|Recompile' }
    if ($LASTEXITCODE -ne 0) { Write-Output "BUILD FAILED at batch $i"; exit 1 }
}
$n = 0
foreach ($f in $flavors) {
    $apk = Get-ChildItem "$proj\proxy\build\outputs\apk\$f\debug" -Filter *.apk -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($apk) { Copy-Item $apk.FullName "$w\apk\fam\$f.apk" -Force; $n++ } else { Write-Output "missing $f" }
}
Write-Output "DONE: $n APKs"
