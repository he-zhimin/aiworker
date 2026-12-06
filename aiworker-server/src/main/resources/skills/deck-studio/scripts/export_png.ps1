param(
    [Parameter(Mandatory=$true)][string]$Pptx,
    [Parameter(Mandatory=$true)][string]$OutDir,
    [int]$Width = 1280,
    [int]$Height = 720
)
$ErrorActionPreference = "Stop"
$pptxPath = (Resolve-Path $Pptx).Path
if (!(Test-Path $OutDir)) { New-Item -ItemType Directory -Path $OutDir | Out-Null }
$outPath = (Resolve-Path $OutDir).Path
$app = $null
$pres = $null
try {
    $app = New-Object -ComObject PowerPoint.Application
    $pres = $app.Presentations.Open($pptxPath, $true, $false, $false)
    $count = $pres.Slides.Count
    for ($i = 1; $i -le $count; $i++) {
        $file = Join-Path $outPath ("slide-{0:D2}.png" -f $i)
        $pres.Slides.Item($i).Export($file, "PNG", $Width, $Height)
    }
    Write-Output ("exported=" + $count)
} finally {
    if ($pres -ne $null) { $pres.Close() }
    if ($app -ne $null) { $app.Quit() }
    [System.Runtime.Interopservices.Marshal]::ReleaseComObject($app) | Out-Null
    [GC]::Collect()
}