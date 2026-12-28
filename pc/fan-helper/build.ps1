# Builds the fan helper (CPU sensors + USB lights-reset helper; fan control removed 2026-12-16) and puts it
# where the Kynthos installer picks it up (pc/src-tauri/resources/fan-helper). Needs the .NET SDK (dotnet build).
# -SelfTestOnly builds and runs only the protocol self test (needs nothing but Windows).
param([switch]$SelfTestOnly)
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$csc = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\csc.exe"
$test = Join-Path $env:TEMP "kynthos-fan-selftest.exe"
& $csc -nologo "-out:$test" "$here\src\Protocol.cs" "$here\selftest\SelfTest.cs"
if ($LASTEXITCODE -ne 0) { exit 1 }
& $test
if ($LASTEXITCODE -ne 0) { "self test failed"; exit 1 }
if ($SelfTestOnly) { exit 0 }
$out = Join-Path $here "..\src-tauri\resources\fan-helper"
if (Get-Command dotnet -ErrorAction SilentlyContinue) {
    dotnet build "$here\KynthosFanHelper.csproj" -c Release -o $out
    exit $LASTEXITCODE
}
# No .NET SDK: Windows' own compiler, with the libraries that are already in the output folder.
$refs = Get-ChildItem $out -Filter *.dll | Where-Object Name -in 'LibreHardwareMonitorLib.dll', 'HidSharp.dll' | ForEach-Object { "-r:$($_.FullName)" }
if (-not $refs) { "The libraries are missing in $out. Install the .NET SDK and run this again."; exit 1 }
$src = Get-ChildItem "$here\src" -Filter *.cs | ForEach-Object FullName
$facade = "$env:WINDIR\Microsoft.NET\Framework64\v4.0.30319\netstandard.dll"
if (Test-Path $facade) { $refs += "-r:$facade" }
& $csc -nologo -target:winexe -platform:x64 -optimize+ "-win32manifest:$here\app.manifest" "-out:$out\KynthosFanHelper.exe" $refs $src
exit $LASTEXITCODE
