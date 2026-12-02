# 把本工程的源码灌进一个由 Android Studio 新建的空工程里。
# 用法：
#   .\tools\inject-into-new-project.ps1 -Target "C:\Users\klt\Desktop\deepseek\WeChatApp"
#   .\tools\inject-into-new-project.ps1 -Target "..." -DryRun     # 只看要做什么，不动文件
# 设计原则：先校验、再备份、后覆盖；包名不对直接停手。

param(
    [Parameter(Mandatory = $true)][string]$Target,
    [switch]$DryRun
)

$ErrorActionPreference = "Stop"

function Fail($msg) { Write-Host "[中止] $msg" -ForegroundColor Red; exit 1 }
function Info($msg) { Write-Host "[信息] $msg" -ForegroundColor Cyan }
function Ok($msg)   { Write-Host "[完成] $msg" -ForegroundColor Green }
function Warn($msg) { Write-Host "[注意] $msg" -ForegroundColor Yellow }

# ---------- 定位源工程 ----------
$Src = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
$SrcMain = Join-Path $Src "app\src\main"
if (-not (Test-Path $SrcMain)) { Fail "找不到源工程 app\src\main：$SrcMain" }

# ---------- 校验目标工程 ----------
if (-not (Test-Path $Target)) { Fail "目标目录不存在：$Target" }

$TargetApp = Join-Path $Target "app"
$TargetMain = Join-Path $TargetApp "src\main"
$TargetManifest = Join-Path $TargetMain "AndroidManifest.xml"
$TargetGradle = Join-Path $TargetApp "build.gradle.kts"
if (-not (Test-Path $TargetGradle)) {
    $alt = Join-Path $TargetApp "build.gradle"
    if (Test-Path $alt) { $TargetGradle = $alt } else { Fail "目标不像是 Android 工程：找不到 app\build.gradle(.kts)" }
}

# 关键：必须已经跑过一次 Gradle Sync，否则没有 gradlew / local.properties
$hasWrapper = (Test-Path (Join-Path $Target "gradlew")) -or (Test-Path (Join-Path $Target "gradlew.bat"))
$hasLocalProps = Test-Path (Join-Path $Target "local.properties")
if (-not $hasWrapper) { Warn "目标工程没有 gradlew，请先在 Android Studio 里完成一次 Gradle Sync" }
if (-not $hasLocalProps) { Warn "目标工程没有 local.properties，请先在 Android Studio 里打开并 Sync 一次" }

# ---------- 校验包名 ----------
$expectedPkg = "com.dsh.wechatscheduler"
$actualPkg = $null
if (Test-Path $TargetManifest) {
    $m = Get-Content $TargetManifest -Raw
    if ($m -match 'package\s*=\s*"([^"]+)"') { $actualPkg = $Matches[1] }
}
if (-not $actualPkg) {
    # AGP 8+ 从 build.gradle 的 namespace 读取
    $g = Get-Content $TargetGradle -Raw
    if ($g -match 'namespace\s*=\s*"([^"]+)"') { $actualPkg = $Matches[1] }
}
if ($actualPkg -ne $expectedPkg) {
    Fail ("包名不一致：目标是 '$actualPkg'，需要 '$expectedPkg'。`n" +
          "请在 Android Studio 里新建工程时把 Package name 填成 $expectedPkg")
}
Ok "包名校验通过：$actualPkg"

# ---------- 备份 ----------
if (-not $DryRun) {
    $stamp = Get-Date -Format "yyyyMMdd-HHmmss"
    $backup = Join-Path $Target "_backup_before_inject_$stamp"
    New-Item -ItemType Directory -Path $backup -Force | Out-Null
    if (Test-Path $TargetMain) {
        Copy-Item $TargetMain -Destination (Join-Path $backup "main") -Recurse -Force
    }
    Copy-Item $TargetGradle -Destination (Join-Path $backup (Split-Path -Leaf $TargetGradle)) -Force
    Info "已备份到：$backup"
}

# ---------- 复制源码 ----------
$srcJava = Join-Path $SrcMain "java"
$srcRes  = Join-Path $SrcMain "res"
$srcMan  = Join-Path $SrcMain "AndroidManifest.xml"

$actions = @(
    @{ From = $srcJava; To = (Join-Path $TargetMain "java") },
    @{ From = $srcRes;  To = (Join-Path $TargetMain "res")  },
    @{ From = $srcMan;  To = $TargetManifest                }
)

foreach ($a in $actions) {
    if (-not (Test-Path $a.From)) { Fail "源缺失：$($a.From)" }
    if ($DryRun) {
        Info "[DryRun] 将覆盖 $($a.To)"
        continue
    }
    if (Test-Path $a.To) { Remove-Item $a.To -Recurse -Force }
    $parent = Split-Path -Parent $a.To
    if (-not (Test-Path $parent)) { New-Item -ItemType Directory -Path $parent -Force | Out-Null }
    Copy-Item $a.From -Destination $a.To -Recurse -Force
    Ok "已复制 -> $($a.To.Replace($Target, '.'))"
}

# ---------- 补齐依赖与 minSdk ----------
if (-not $DryRun) {
    $gradle = Get-Content $TargetGradle -Raw
    $changed = $false

    $needDeps = @(
        'androidx.core:core-ktx',
        'androidx.appcompat:appcompat',
        'com.google.android.material:material',
        'androidx.recyclerview:recyclerview'
    )
    $missing = @()
    foreach ($d in $needDeps) {
        if ($gradle -notmatch [regex]::Escape($d)) { $missing += $d }
    }

    if ($missing.Count -gt 0) {
        $add = ""
        if ($gradle -notmatch [regex]::Escape('androidx.core:core-ktx'))      { $add += "    implementation(`"androidx.core:core-ktx:1.13.1`")`r`n" }
        if ($gradle -notmatch [regex]::Escape('androidx.appcompat:appcompat')){ $add += "    implementation(`"androidx.appcompat:appcompat:1.7.0`")`r`n" }
        if ($gradle -notmatch [regex]::Escape('com.google.android.material')) { $add += "    implementation(`"com.google.android.material:material:1.12.0`")`r`n" }
        if ($gradle -notmatch [regex]::Escape('androidx.recyclerview'))       { $add += "    implementation(`"androidx.recyclerview:recyclerview:1.3.2`")`r`n" }

        if ($gradle -match '(?s)dependencies\s*\{') {
            # 在 dependencies 块的第一个换行后插入
            $idx = $gradle.IndexOf("dependencies {")
            $brace = $gradle.IndexOf("{", $idx)
            $nl = $gradle.IndexOf("`n", $brace)
            if ($nl -gt 0) {
                $gradle = $gradle.Substring(0, $nl + 1) + $add + $gradle.Substring($nl + 1)
                $changed = $true
                Ok "已补齐缺失依赖：$($missing -join ', ')"
            }
        } else {
            $gradle += "`r`ndependencies {`r`n$add}`r`n"
            $changed = $true
            Ok "已追加 dependencies 块"
        }
    } else {
        Info "依赖已齐全，无需补齐"
    }

    # minSdk 至少 26（MaterialSwitch / foregroundServiceType 需要）
    if ($gradle -match 'minSdk\s*=\s*(\d+)') {
        $cur = [int]$Matches[1]
        if ($cur -lt 26) {
            $gradle = $gradle -replace 'minSdk\s*=\s*\d+', 'minSdk = 26'
            $changed = $true
            Ok "minSdk 由 $cur 提升到 26"
        } else {
            Info "minSdk = $cur，满足要求"
        }
    } elseif ($gradle -match 'minSdkVersion\s+(\d+)') {
        $cur = [int]$Matches[1]
        if ($cur -lt 26) {
            $gradle = $gradle -replace 'minSdkVersion\s+\d+', 'minSdkVersion 26'
            $changed = $true
            Ok "minSdkVersion 由 $cur 提升到 26"
        }
    }

    if ($changed) {
        Set-Content -Path $TargetGradle -Value $gradle -Encoding UTF8 -NoNewline
        Ok "已更新 $((Split-Path -Leaf $TargetGradle))"
    }
}

Write-Host ""
Ok "注入完毕。接下来："
Write-Host "  1. 回到 Android Studio，点 'Sync Now' 重新同步 Gradle" -ForegroundColor White
Write-Host "  2. 菜单 Build -> Build Bundle(s) / APK(s) -> Build APK(s)" -ForegroundColor White
Write-Host "  3. APK 产物：$Target\app\build\outputs\apk\debug\app-debug.apk" -ForegroundColor White
