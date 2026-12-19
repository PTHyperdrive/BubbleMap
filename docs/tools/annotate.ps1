# Draws numbered callouts on an app screenshot for the user guide (System.Drawing, no extra installs).
#   annotate.ps1 -In raw.png -Xml raw.xml -Out guide.png -Ids "status_chip,mode_group,btn_send" [-CropTop 110]
# Boxes come from the uiautomator dump (exact view bounds by resource-id); numbers follow the order of -Ids.
param(
    [Parameter(Mandatory)] [string] $In,
    [Parameter(Mandatory)] [string] $Xml,
    [Parameter(Mandatory)] [string] $Out,
    [Parameter(Mandatory)] [string] $Ids,
    [int] $CropTop = 110,
    [int] $CropBottom = 0,
    [double] $Scale = 0.5
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

[xml] $dump = Get-Content -Raw -Encoding UTF8 $Xml
function Get-Bounds([string] $id) {
    $node = $dump.SelectNodes("//node[@resource-id='dev.bubblemap:id/$id']") | Select-Object -First 1
    if (-not $node) { return $null }
    $m = [regex]::Match($node.bounds, '\[(\d+),(\d+)\]\[(\d+),(\d+)\]')
    return [System.Drawing.Rectangle]::FromLTRB([int]$m.Groups[1].Value, [int]$m.Groups[2].Value, [int]$m.Groups[3].Value, [int]$m.Groups[4].Value)
}

$src = [System.Drawing.Image]::FromFile((Resolve-Path $In))
$h = $src.Height - $CropTop - $CropBottom
$canvas = New-Object System.Drawing.Bitmap($src.Width, $h)
$g = [System.Drawing.Graphics]::FromImage($canvas)
$g.SmoothingMode = 'AntiAlias'
$g.TextRenderingHint = 'AntiAliasGridFit'
$g.DrawImage($src, (New-Object System.Drawing.Rectangle(0, 0, $src.Width, $h)),
    (New-Object System.Drawing.Rectangle(0, $CropTop, $src.Width, $h)), 'Pixel')

$accent = [System.Drawing.Color]::FromArgb(255, 255, 82, 82)
$pen = New-Object System.Drawing.Pen($accent, 7)
$fill = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(40, 255, 82, 82))
$badge = New-Object System.Drawing.SolidBrush($accent)
$white = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::White)
$font = New-Object System.Drawing.Font('Segoe UI', 30, [System.Drawing.FontStyle]::Bold, [System.Drawing.GraphicsUnit]::Pixel)
$fmt = New-Object System.Drawing.StringFormat
$fmt.Alignment = 'Center'; $fmt.LineAlignment = 'Center'

function Add-RoundRect($path, $r, [int] $rad) {
    $d = 2 * $rad
    $path.AddArc($r.X, $r.Y, $d, $d, 180, 90); $path.AddArc($r.Right - $d, $r.Y, $d, $d, 270, 90)
    $path.AddArc($r.Right - $d, $r.Bottom - $d, $d, $d, 0, 90); $path.AddArc($r.X, $r.Bottom - $d, $d, $d, 90, 90)
    $path.CloseFigure()
}

$n = 0
foreach ($id in ($Ids -split ',')) {
    $n++
    $b = Get-Bounds $id.Trim()
    if (-not $b) { Write-Warning "id not on screen: $id"; continue }
    $r = New-Object System.Drawing.Rectangle(($b.X - 10), ($b.Y - $CropTop - 10), ($b.Width + 20), ($b.Height + 20))
    if ($r.Bottom -lt 0 -or $r.Y -gt $h) { Write-Warning "id cropped away: $id"; continue }
    $path = New-Object System.Drawing.Drawing2D.GraphicsPath
    Add-RoundRect $path $r 22
    $g.FillPath($fill, $path); $g.DrawPath($pen, $path)
    # number badge on the left edge, vertically centred on the box
    $cx = [Math]::Max(34, $r.X - 6); $cy = $r.Y + [Math]::Min(34, $r.Height / 2)
    $g.FillEllipse($badge, $cx - 30, $cy - 30, 60, 60)
    $g.DrawString("$n", $font, $white, (New-Object System.Drawing.RectangleF(($cx - 30), ($cy - 30), 60, 60)), $fmt)
}

$outW = [int]($canvas.Width * $Scale); $outH = [int]($canvas.Height * $Scale)
$small = New-Object System.Drawing.Bitmap($outW, $outH)
$g2 = [System.Drawing.Graphics]::FromImage($small)
$g2.InterpolationMode = 'HighQualityBicubic'; $g2.SmoothingMode = 'AntiAlias'
$g2.DrawImage($canvas, 0, 0, $outW, $outH)
New-Item -ItemType Directory -Force (Split-Path -Parent $Out) | Out-Null
$small.Save($Out, [System.Drawing.Imaging.ImageFormat]::Png)
$g.Dispose(); $g2.Dispose(); $canvas.Dispose(); $small.Dispose(); $src.Dispose()
"$Out  ($outW x $outH, $n callouts)"
