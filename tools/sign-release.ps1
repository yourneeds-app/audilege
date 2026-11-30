param(
    [Parameter(Mandatory)][string]$UnsignedApk,
    [Parameter(Mandatory)][string]$OutputApk,
    [Parameter(Mandatory)][string]$BuildTools
)
$ErrorActionPreference = 'Stop'
$signer = Join-Path $BuildTools 'apksigner.bat'
$folder = Join-Path $env:LOCALAPPDATA 'YourNeeds\AudilegeSigning'
$key = Join-Path $folder 'audilege-release.p12'
$lineage = Join-Path $folder 'audilege.lineage'
$expected = @(
    '4f213ccaa7ae2fae65be478c68a24cd0ac5fce353c520f1f8aa007b78ef1bd23',
    '347f9e3cd9701fdff7654489a2c1add2675b396e8cceb97db0a57424b5059c9b'
)
$out = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputApk)
if (Test-Path -LiteralPath $out) { throw 'Output already exists. Use a fresh APK path.' }
$pending = "$out.$([guid]::NewGuid()).apk"
try {
    $protected = Get-Content -Raw -LiteralPath (Join-Path $folder 'password.dpapi') | ConvertTo-SecureString
    $env:AUDILEGE_SIGN_PASSWORD = [Net.NetworkCredential]::new('', $protected).Password
    & $signer sign --min-sdk-version 28 --rotation-min-sdk-version 28 --v1-signing-enabled false --v2-signing-enabled false --v3-signing-enabled true --v4-signing-enabled false --lineage $lineage --ks $key --ks-key-alias audilege-release --ks-pass env:AUDILEGE_SIGN_PASSWORD --out $pending $UnsignedApk
    if ($LASTEXITCODE -ne 0) { throw 'APK signing failed' }
    $report = & $signer lineage --in $pending --print-certs -v
    if ($LASTEXITCODE -ne 0) { throw 'Invalid APK signing lineage' }
    $chain = @($report | ForEach-Object { if ($_ -match '^Signer #\d+ in lineage certificate SHA-256 digest: ([0-9a-f]{64})$') { $Matches[1] } })
    if (($chain -join ',') -ne ($expected -join ',')) { throw 'Unexpected APK signing lineage' }
    $predecessor = (($report -join "`n") -split '(?m)^Signer #2 in lineage certificate DN:')[0]
    # Android 9 verifies ownership of AndroidX's signature-protected receiver permission on upgrade.
    foreach ($capability in @('installed data', 'permission')) {
        if ($predecessor -notmatch "(?m)^Has $capability capability\s*:\s*true\s*$") { throw "Missing predecessor capability: $capability" }
    }
    foreach ($api in @(28, 32, 33, 35)) {
        $report = & $signer verify --verbose --print-certs --min-sdk-version $api --max-sdk-version $api $pending
        if ($LASTEXITCODE -ne 0 -or $report -notcontains "Signer #1 certificate SHA-256 digest: $($expected[-1])") { throw "APK signature verification failed on API $api" }
    }
    Move-Item -LiteralPath $pending -Destination $out
    Write-Output "Verified Audilege release certificate: $($expected[-1])"
} finally {
    Remove-Item Env:AUDILEGE_SIGN_PASSWORD -ErrorAction SilentlyContinue
    if (Test-Path -LiteralPath $pending) { Remove-Item -LiteralPath $pending }
}
