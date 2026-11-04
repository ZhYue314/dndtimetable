param(
    [Parameter(Mandatory = $true)][string]$Version,                         # 如 1.1.05-test / 1.1
    [Parameter(Mandatory = $true)][ValidateSet('test', 'official')][string]$Channel,
    [Parameter(Mandatory = $true)][string]$Apk,                            # app/build/outputs/apk/release/app-release.apk
    [Parameter(Mandatory = $true)][string]$NotesFile,                      # 更新说明正文（UTF-8）
    [switch]$SkipPages,
    [switch]$SkipGitHub,
    [switch]$DryRun
)
# 发布一个版本到更新通道：上传 APK 到 Cloudflare Pages + 写 update(-test).json，并创建 GitHub Release（兜底）。
# 配置读 tools/local.env（/tools/* 已 gitignore，仅发布脚本本身入库）。
# 兼容 Windows PowerShell 5.1（本机只有 5.1，不能用 Invoke-RestMethod -Form）。
#
# 硬校验（防止「清单版本 ≠ 包内版本」的更新死循环，以及 -test 包污染正式仓库）：
#   1. $Version 与 APK 内 versionName 必须一致、包名必须 com.dndtimetable、versionCode 必须为 1；
#   2. -Channel official 只接受 X.Y，-Channel test 只接受 X.Y-test / X.Y.ZZ-test；
#   3. 更新说明文件必须存在且非空。
#
# 工程化（2026-11-04）：
#   P1-7 整站部署前拉取「另一通道」的线上清单 + APK 合并进站点目录，避免 test 发布抹掉线上 update.json（反之亦然）；
#   P1-8 发布时把 R8 mapping 归档到 docs/analysis/release-<ver>/mapping-<ver>/（/docs/analysis/ 已 gitignore），
#        并写 release-info.txt 记录 版本↔commit；构建产物不存在时只告警、不阻断发布。
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'   # PS5.1 的 Invoke-WebRequest 进度条会显著拖慢下载
try { [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12 } catch { }
$site = Join-Path $PSScriptRoot 'publish-site'
$statePath = Join-Path $PSScriptRoot 'publish-state.json'
$repoRoot = Split-Path $PSScriptRoot -Parent
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
function WriteJson($path, $obj) {
    [System.IO.File]::WriteAllText($path, ($obj | ConvertTo-Json -Depth 5), $utf8NoBom)
}

# ---------------- P1-7 双通道清单保护 ----------------
# wrangler pages deploy 是「整站快照」：站点目录里没有的文件，部署后线上就会消失。
# 若本地 tools/publish-site/ 只有当前通道，先发 official 再发 test 会抹掉线上 update.json（反之亦然）。
# 对策：部署前从 Pages 拉另一通道的清单（HTTP 200 且 version 符合该通道规则才算有效），
#       把清单和对应 APK（apk/v<version>/app-release.apk）合并进站点目录，并纳入清理保留列表。
# 拉取失败只告警不阻断（首次发布时另一通道本来就不存在，返回 404 属正常）。
function Restore-OtherChannel {
    param(
        [Parameter(Mandatory = $true)][string]$SiteDir,
        [Parameter(Mandatory = $true)][string]$BaseUrl,
        [Parameter(Mandatory = $true)][ValidateSet('test', 'official')][string]$CurrentChannel,
        [int]$TimeoutSec = 30
    )
    $result = [pscustomobject]@{
        Preserved = $false; Channel = $null; Version = $null; ManifestFile = $null; File = $null; Warnings = @()
    }
    if ($CurrentChannel -eq 'official') {
        $otherChannel = 'test'
        $otherManifest = 'update-test.json'
        $verPattern = '^\d+\.\d+(\.\d{2})?-test$'
    } else {
        $otherChannel = 'official'
        $otherManifest = 'update.json'
        $verPattern = '^\d+\.\d+$'
    }
    $result.Channel = $otherChannel
    $manifestUrl = "$BaseUrl/$otherManifest"
    try {
        $resp = Invoke-WebRequest -Uri $manifestUrl -UseBasicParsing -TimeoutSec $TimeoutSec -ErrorAction Stop
    } catch {
        $result.Warnings = @("另一通道清单拉取失败（$manifestUrl），本次不做合并保护：$($_.Exception.Message)")
        return $result
    }
    if ($resp.StatusCode -ne 200) {
        $result.Warnings = @("另一通道清单返回 HTTP $($resp.StatusCode)（$manifestUrl），本次不做合并保护")
        return $result
    }
    try {
        $m = $resp.Content | ConvertFrom-Json
    } catch {
        $result.Warnings = @("另一通道清单不是合法 JSON（$manifestUrl），本次不做合并保护：$($_.Exception.Message)")
        return $result
    }
    $otherVer = [string]$m.version
    if ([string]::IsNullOrWhiteSpace($otherVer) -or -not ($otherVer -match $verPattern)) {
        $result.Warnings = @("另一通道清单 version 非法（'$otherVer' 不匹配 $verPattern，$manifestUrl），本次不做合并保护")
        return $result
    }
    $result.Version = $otherVer
    $otherRel = "apk/v$otherVer/app-release.apk"
    $result.File = $otherRel
    $result.ManifestFile = $otherManifest
    $destApk = Join-Path $SiteDir $otherRel
    try {
        New-Item -ItemType Directory -Force -Path (Split-Path $destApk) | Out-Null
        Invoke-WebRequest -Uri "$BaseUrl/$otherRel" -UseBasicParsing -TimeoutSec ([Math]::Max($TimeoutSec, 120)) -OutFile $destApk -ErrorAction Stop
    } catch {
        if (Test-Path $destApk) { Remove-Item $destApk -Force -ErrorAction SilentlyContinue }
        $result.Warnings = @("另一通道清单存在（v$otherVer）但 APK 下载失败（$BaseUrl/$otherRel），本次不做合并保护：$($_.Exception.Message)")
        $result.File = $null
        return $result
    }
    if ($m.PSObject.Properties.Name -contains 'sha256' -and $m.sha256) {
        $actual = (Get-FileHash $destApk -Algorithm SHA256).Hash.ToLower()
        if ($actual -ne ([string]$m.sha256).ToLower()) {
            Remove-Item $destApk -Force -ErrorAction SilentlyContinue
            $result.Warnings = @("另一通道 APK sha256 与线上清单不一致（v$otherVer），本次不做合并保护（防止把损坏包带到线上）")
            $result.File = $null
            return $result
        }
    }
    [System.IO.File]::WriteAllText((Join-Path $SiteDir $otherManifest), ($m | ConvertTo-Json -Depth 5), (New-Object System.Text.UTF8Encoding($false)))
    $result.Preserved = $true
    return $result
}

# ---------------- P1-8 R8 mapping 归档 ----------------
# 正式版混淆后，崩溃栈需靠 mapping.txt 还原。发布时把 app/build/outputs/mapping/release/ 复制到
# docs/analysis/release-<ver>/mapping-<ver>/，并写 release-info.txt 记版本↔commit（供事后还原）。
# 构建产物不存在（如只发 GitHub、未构建 release）时告警并继续，不阻断发布。
function Save-MappingArchive {
    param(
        [Parameter(Mandatory = $true)][string]$SourceDir,
        [Parameter(Mandatory = $true)][string]$ReleaseDir,
        [Parameter(Mandatory = $true)][string]$MappingName,
        [Parameter(Mandatory = $true)][string]$Version,
        [Parameter(Mandatory = $true)][string]$Channel,
        [string]$ApkPath = '',
        [string]$ApkSha = '',
        [long]$ApkSize = 0,
        [string]$RepoRoot = '',
        [switch]$PlanOnly
    )
    if (-not (Test-Path $SourceDir)) {
        Write-Warning "   [mapping] 未找到构建产物目录：$SourceDir（本次不归档 mapping，发布继续）"
        return $null
    }
    $files = @(Get-ChildItem -Path $SourceDir -File -ErrorAction SilentlyContinue)
    $bytes = 0
    foreach ($f in $files) { $bytes = $bytes + $f.Length }
    $dest = Join-Path $ReleaseDir $MappingName
    if ($PlanOnly) {
        Write-Host "   [dry] mapping 归档计划：$SourceDir -> $dest（$($files.Count) 个文件，$([Math]::Round($bytes / 1MB, 1)) MB）"
        return $null
    }
    New-Item -ItemType Directory -Force -Path $dest | Out-Null
    Copy-Item -Path (Join-Path $SourceDir '*') -Destination $dest -Recurse -Force
    $commit = 'unknown'
    $dirty = 'unknown'
    if ($RepoRoot -and (Test-Path (Join-Path $RepoRoot '.git'))) {
        try {
            $c = & git -C $RepoRoot rev-parse --short HEAD 2>$null
            if ($LASTEXITCODE -eq 0 -and $c) { $commit = ([string]($c | Select-Object -First 1)).Trim() }
            $st = & git -C $RepoRoot status --porcelain 2>$null
            $dirty = 'no'
            if ($LASTEXITCODE -eq 0 -and $st) { $dirty = 'yes' }
        } catch {
            Write-Warning "   [mapping] 读取 git 版本信息失败（不影响归档）：$($_.Exception.Message)"
        }
    }
    $lines = @(
        '# 发布归档信息（tools/publish-update.ps1 自动生成）'
        "version: $Version"
        "channel: $Channel"
        "commit: $commit (dirty: $dirty)"
        "apk: $ApkPath"
        "apkSize: $ApkSize ($([Math]::Round($ApkSize / 1MB, 2)) MB)"
        "apkSha256: $ApkSha"
        "mappingDir: $MappingName/"
        "archivedAt: $((Get-Date).ToString('yyyy-MM-dd HH:mm:ss zzz'))"
    )
    [System.IO.File]::WriteAllText((Join-Path $dest 'release-info.txt'), (($lines -join "`n") + "`n"), (New-Object System.Text.UTF8Encoding($false)))
    Write-Host "   [mapping] 已归档 $($files.Count) 个文件（$([Math]::Round($bytes / 1MB, 1)) MB）到 $dest，commit=$commit"
    return $dest
}

# ---------------- 参数与渠道校验 ----------------
$ver = $Version.Trim().TrimStart('v', 'V')
if ([string]::IsNullOrWhiteSpace($ver)) { throw '-Version 不能为空' }
if ($Channel -eq 'official') {
    if ($ver -notmatch '^\d+\.\d+$') {
        throw "-Channel official 的版本号必须是 X.Y（当前 '$ver'）；测试包请用 -Channel test，或先确认版本号规范（03-standards §1.11）"
    }
} else {
    if ($ver -notmatch '^\d+\.\d+(\.\d{2})?-test$') {
        throw "-Channel test 的版本号必须是 X.Y-test 或 X.Y.ZZ-test（ZZ 两位从 01 起，当前 '$ver'）"
    }
}

# ---------------- 读取配置 ----------------
$cfg = @{}
$envPath = Join-Path $PSScriptRoot 'local.env'
if (-not (Test-Path $envPath)) { throw "缺少配置文件：$envPath" }
foreach ($line in (Get-Content $envPath -Encoding UTF8)) {
    if ($line -match '^\s*([A-Za-z0-9_]+)\s*=\s*(.*)$') { $cfg[$Matches[1]] = $Matches[2].Trim() }
}

if (-not (Test-Path $NotesFile)) { throw "更新说明文件不存在：$NotesFile" }
$notes = (Get-Content $NotesFile -Raw -Encoding UTF8).Trim()
if ([string]::IsNullOrWhiteSpace($notes)) { throw "更新说明文件为空：$NotesFile" }

$apkPath = (Resolve-Path $Apk).Path
$tag = "v$ver"
$project = if ($cfg['PAGES_PROJECT']) { $cfg['PAGES_PROJECT'] } else { 'dndtimetable' }
$pagesBase = "https://$project.pages.dev"
$rel = "apk/$tag/app-release.apk"
$manifestName = if ($Channel -eq 'test') { 'update-test.json' } else { 'update.json' }
$otherManifestName = if ($Channel -eq 'test') { 'update.json' } else { 'update-test.json' }
$ghRepo = if ($Channel -eq 'test') { 'ZhYue314/dndtimetable-test' } else { 'ZhYue314/dndtimetable' }
# P1-8 归档目标：docs/analysis/release-<ver>/mapping-<ver>/（与分析报告同目录，已被 /docs/analysis/ gitignore）
$mappingSrc = Join-Path $repoRoot 'app\build\outputs\mapping\release'
$releaseDir = Join-Path $repoRoot "docs\analysis\release-$ver"
$mappingName = "mapping-$ver"

# ---------------- APK 内版本校验（必须与 -Version 一致） ----------------
function Get-AaptPath {
    $sdkDir = $null
    $lp = Join-Path (Split-Path $PSScriptRoot -Parent) 'local.properties'
    if (Test-Path $lp) {
        foreach ($line in (Get-Content $lp -Encoding UTF8)) {
            if ($line -match '^\s*sdk\.dir\s*=\s*(.+)$') { $sdkDir = $Matches[1].Trim() }
        }
    }
    if (-not $sdkDir) { $sdkDir = $env:ANDROID_HOME }
    if (-not $sdkDir) { $sdkDir = $env:ANDROID_SDK_ROOT }
    if (-not $sdkDir) { throw '找不到 Android SDK：local.properties 缺 sdk.dir，且未设置 ANDROID_HOME / ANDROID_SDK_ROOT' }
    $sdkDir = $sdkDir.Replace('\:', ':').Replace('\\', '\')
    $btRoot = Join-Path $sdkDir 'build-tools'
    $bt = Get-ChildItem $btRoot -Directory -ErrorAction SilentlyContinue | Sort-Object Name -Descending | Select-Object -First 1
    if (-not $bt) { throw "Android build-tools 不存在：$btRoot" }
    foreach ($name in @('aapt.exe', 'aapt2.exe', 'aapt', 'aapt2')) {
        $p = Join-Path $bt.FullName $name
        if (Test-Path $p) { return $p }
    }
    throw "build-tools 中找不到 aapt/aapt2：$($bt.FullName)"
}

$aapt = Get-AaptPath
$badging = & $aapt dump badging $apkPath 2>&1
if ($LASTEXITCODE -ne 0) { throw "aapt 读取 APK 失败：$apkPath" }
$packageLine = $badging | Select-String -Pattern '^package:' | Select-Object -First 1
if (-not $packageLine) { throw "aapt 输出中没有 package 行：$apkPath" }
if ($packageLine.Line -match "name='([^']+)'\s+versionCode='([^']+)'\s+versionName='([^']+)'") {
    $apkPkg = $Matches[1]
    $apkCode = $Matches[2]
    $apkName = $Matches[3]
} else {
    throw "无法解析 aapt badging 输出：$($packageLine.Line)"
}

if ($apkPkg -ne 'com.dndtimetable') { throw "APK 包名不是 com.dndtimetable（实际 '$apkPkg'）：$apkPath" }
if ($apkName -ne $ver) {
    throw "清单版本 '$ver' 与 APK 内 versionName '$apkName' 不一致。" +
        '请先改 app/build.gradle.kts 的 versionName 并重新执行 assembleRelease（禁止复用旧 APK）。'
}
if ($apkCode -ne '1') {
    throw "APK versionCode 应为 1（03-standards §1.11 固定 versionCode），实际 '$apkCode'。如规范变更请先同步文档与本校验。"
}

$size = (Get-Item $apkPath).Length
$sha = (Get-FileHash $apkPath -Algorithm SHA256).Hash.ToLower()

Write-Output "== 发布 $Channel $tag（$([Math]::Round($size / 1MB, 2)) MB, sha256=$($sha.Substring(0, 12))...）"
Write-Output "   APK 校验通过：package=$apkPkg versionName=$apkName versionCode=$apkCode"
Write-Output "   清单: $pagesBase/$manifestName"

if ($DryRun) {
    Write-Output "   [dry] 校验通过；未写入站点目录/状态文件，未部署 Pages，未创建 Release"
    Write-Output "   [dry] Pages 目标目录: $site"
    if (-not $SkipPages) {
        Write-Output "   [dry] 双通道保护：部署前拉取 $pagesBase/$otherManifestName，存在则下载其 APK 到 site 并保留"
    }
    $null = Save-MappingArchive -SourceDir $mappingSrc -ReleaseDir $releaseDir -MappingName $mappingName `
        -Version $ver -Channel $Channel -RepoRoot $repoRoot -PlanOnly
    if (-not $SkipGitHub) { Write-Output "   [dry] gh release create $tag $apkPath -R $ghRepo --notes-file $NotesFile" }
    return
}

# ---------------- P1-8：先归档 mapping（Pages/Release 失败也不丢构建符号） ----------------
$null = Save-MappingArchive -SourceDir $mappingSrc -ReleaseDir $releaseDir -MappingName $mappingName `
    -Version $ver -Channel $Channel -ApkPath $apkPath -ApkSha $sha -ApkSize $size -RepoRoot $repoRoot

# ---------------- 写站点目录（整站部署：先放 APK 与清单） ----------------
New-Item -ItemType Directory -Force -Path $site, (Join-Path $site 'apk') | Out-Null
$dest = Join-Path $site $rel
New-Item -ItemType Directory -Force -Path (Split-Path $dest) | Out-Null
Copy-Item $apkPath $dest -Force
WriteJson (Join-Path $site $manifestName) ([ordered]@{
        version = $ver; notes = $notes; size = [long]$size; sha256 = $sha
    })

# 通道 → 当前版本，用于清理旧 APK（两个通道各留一份当前包）
$state = @{}
if (Test-Path $statePath) {
    (Get-Content $statePath -Raw -Encoding UTF8 | ConvertFrom-Json).PSObject.Properties |
        ForEach-Object { $state[$_.Name] = $_.Value }
}
$state[$Channel] = [ordered]@{ version = $ver; file = $rel }

# ---------------- P1-7：部署前合并另一通道（失败只告警，不阻断发布） ----------------
if (-not $SkipPages) {
    $remote = Restore-OtherChannel -SiteDir $site -BaseUrl $pagesBase -CurrentChannel $Channel
    foreach ($w in $remote.Warnings) { Write-Warning "   $w" }
    if ($remote.Preserved) {
        $state[$remote.Channel] = [ordered]@{ version = $remote.Version; file = $remote.File }
        Write-Output "   已合并另一通道：$($remote.Channel) v$($remote.Version)（$($remote.ManifestFile) + $($remote.File)）"
    }
}

# 旧 APK 清理必须放在部署之前：否则删掉的只是本地文件，本次整站部署仍会把线上旧包保留下来。
# keep = 清理保留列表，含当前通道 + 刚合并的另一通道（state 里没有的旧版本目录全部移除）。
$keep = @($state.Values | ForEach-Object { $_.file })
Get-ChildItem (Join-Path $site 'apk') -Directory -ErrorAction SilentlyContinue |
    Where-Object { $keep -notcontains "apk/$($_.Name)/app-release.apk" } |
    Remove-Item -Recurse -Force

if (-not $SkipPages) {
    if (-not $cfg['CLOUDFLARE_API_TOKEN'] -or -not $cfg['CLOUDFLARE_ACCOUNT_ID']) {
        throw 'tools/local.env 缺少 CLOUDFLARE_API_TOKEN / CLOUDFLARE_ACCOUNT_ID'
    }
    $env:CLOUDFLARE_API_TOKEN = $cfg['CLOUDFLARE_API_TOKEN']
    $env:CLOUDFLARE_ACCOUNT_ID = $cfg['CLOUDFLARE_ACCOUNT_ID']
    & npx.cmd --yes wrangler@4 pages deploy $site --project-name $project --branch main
    if ($LASTEXITCODE -ne 0) { throw 'Pages 部署失败' }
}
if (-not $SkipGitHub) {
    & gh release create $tag $apkPath -R $ghRepo --title $tag --notes-file $NotesFile
    if ($LASTEXITCODE -ne 0) { Write-Warning '   gh release create 失败（Pages 清单已生效，可稍后手动补发 Release）' }
}

WriteJson $statePath $state
Write-Output "== 完成：$pagesBase/$manifestName"
