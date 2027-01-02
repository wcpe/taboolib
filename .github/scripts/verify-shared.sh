#!/usr/bin/env bash
# 执行本轮发布的固定场景。只在摘要中输出场景标识、状态和原因。
set -euo pipefail
umask 077
summary() {
    echo "$1"
    if [[ -n ${GITHUB_STEP_SUMMARY:-} ]]; then echo "$1" >> "$GITHUB_STEP_SUMMARY"; fi
}
fail() {
    summary "$1，阻断发布。"
    exit 1
}
work=$(realpath "$1" 2>/dev/null) || fail "找不到验收目录"
[[ -r $work/manifest.tsv ]] || fail "缺少候选清单"
IFS=$'\t' read -r version revision previous count < "$work/manifest.tsv"
candidate=$(sha256sum "$work/manifest.tsv" | cut -d' ' -f1)
repo="$work/repo"
attachment="$work/TabooLibProvider-$version.jar"
mkdir -p "$work/logs"
# 使用同一验收器准备附件，已有附件只能原样复核。
./gradlew prepareReleaseAttachment --offline --no-parallel --console=plain --warn --max-workers=4 \
    "-Pversion=$version" "-PreleaseDir=$work" > "$work/logs/attachment.log" 2>&1 || fail "候选清单或 Provider 附件不符"
summary "候选版本 $version，提交 $revision，模块 $count 个，清单 SHA-256 为 $candidate。"
summary "Provider SHA-256 为 $(sha256sum "$attachment" | cut -d' ' -f1)。"
summary "上一正式版消费者为 $previous。玩家场景验证入服与重连，无人服不执行客户端交互，代理不执行游戏服检查。"
flags=(--console=plain --warn --max-workers=3)
if [[ -n ${REHEARSAL_FIXTURES:-} ]]; then
    fixtures=$(realpath "$REHEARSAL_FIXTURES" 2>/dev/null) || fail "测试资源目录不可用"
    flags+=(--offline "-PfixtureRepo=$fixtures/repository")
else
    for task in prepareE2eFull1201 prepareE2eFoliaThreadModel; do
        ./gradlew ":e2e:harness:$task" "${flags[@]}" "-Pversion=$version" > "$work/logs/$task.log" 2>&1 || {
            summary "未完成：测试服环境准备失败，阻断发布。"
            exit 1
        }
    done
fi

# 所有必需平台只接受登记版本的原始字节，离线种子也执行相同检查。
declare -A hashes
mkdir "$work/servers"
while IFS=$'\t' read -r platform build hash url; do
    [[ $platform =~ ^(paper|folia|bungee|velocity)$ && $hash =~ ^[0-9a-f]{64}$ && $url == https://* ]] || fail "固定启动包清单无效"
    target="$work/servers/$platform.jar"
    if [[ -n ${fixtures:-} ]]; then
        cp "$fixtures/$platform.jar" "$target" 2>/dev/null || fail "$platform 未执行：缺少启动包或无法读取"
    else
        curl -q --proto '=https' --proto-redir '=https' --fail --silent --location --max-time 180 --retry 2 \
            -A "TabooLib-release-validation/1.0 (https://github.com/wcpe/taboolib)" "$url" -o "$target" || fail "$platform 启动包下载失败"
    fi
    [[ $(sha256sum "$target" | cut -d' ' -f1) == "$hash" ]] || {
        summary "$platform 启动包摘要不符，阻断发布。"; exit 1
    }
    hashes[$platform]=$hash
    summary "$platform 构建 $build，SHA-256 为 $hash。"
done < build-logic/release/servers.tsv

run_case() {
    local platform=$1 mode=$2 scene="$1-$2" consumer="$version" source="$repo"
    local folder="$work/runs/$scene"
    if [[ $mode == previous ]]; then
        consumer="$previous"
        source=${fixtures:+"$fixtures/repository"}
        source=${source:-https://maven.wcpe.top/repository/maven-tabooproject-release/}
    fi
    local args=("-Pplatform=$platform" "-PframeworkVersion=$consumer" "-PconsumerRepo=$source"
        "-PcandidateId=$candidate" "-PproviderJar=$attachment" "-Pmodules=$repo" "-PrunRoot=$folder" -Prounds=2)
    if [[ $platform == paper || $platform == folia ]]; then
        local backend=v1201
        if [[ $platform == folia ]]; then backend=folia; fi
        local seed="$PWD/e2e/harness/build/mc-testkit/run-$backend"
        if [[ -n ${fixtures:-} ]]; then seed="$fixtures/$platform"; fi
        if [[ ! -f $seed/eula.txt ]]; then summary "$scene 未执行：缺少测试服种子。"; return 1; fi
        args+=(-Pmixed=true "-Pseed=$seed")
        if [[ $mode == empty ]]; then args+=(-PserverVersion=1.20.1); else args+=(-PplayerVersion=1.20.1); fi
    else
        local seed="$work/proxy"
        if [[ -n ${fixtures:-} ]]; then seed="$fixtures/$platform"; fi
        args+=("-Pseed=$seed")
        if [[ $mode == current ]]; then args+=(-PproxyKether=true); fi
    fi
    args+=("-PserverJar=$work/servers/$platform.jar" "-PserverSha=${hashes[$platform]}")
    if [[ -n ${fixtures:-} ]]; then args+=("-PmcbotBin=$fixtures/mcbot"); fi
    mkdir "$folder"
    if ! ./gradlew -p e2e/shared-provider sharedProviderE2e "${flags[@]}" "${args[@]}" \
            "-Dmaven.repo.local=$work/isolated" > "$work/logs/$scene.log" 2>&1; then
        summary "$scene 失败：构建、实机运行或回执校验失败，阻断发布。"
        return 1
    fi
    # 只保留回执、实际加载的插件和本次补全模块，避免世界和缓存挤满磁盘。
    for home in "$folder"/run-*; do
        rm -rf -- "$home"/{world,world_nether,world_the_end,cache,versions,tmp,assets,logs,.taboolib}
        find "$home/libraries" -mindepth 1 -maxdepth 1 ! -name top -exec rm -rf -- {} +
    done
    summary "$scene 已执行冷启动和缓存重启，待核对构件与回执。"
}

mkdir "$work/runs"
dfu="$work/proxy/libraries/com/mojang/datafixerupper/4.0.26"
mkdir -p "$dfu"
cp .tools/libs/datafixerupper-4.0.26.jar "$dfu/"
sha1sum "$dfu/datafixerupper-4.0.26.jar" | cut -d' ' -f1 > "$dfu/datafixerupper-4.0.26.jar.sha1"
for platform in paper folia; do
    for mode in current previous empty; do run_case "$platform" "$mode"; done
done
for platform in bungee velocity afybroker; do
    if [[ $platform == afybroker ]]; then
        if [[ -z ${AFYBROKER_SHA256:-} && -z ${fixtures:-} && ! -f "$work/afybroker.jar" ]]; then
            summary "AfyBroker 未执行：仓库未配置启动包及摘要，不计通过。"
            echo '未配置启动包' > "$work/runs/afybroker.skip"
            continue
        fi
        [[ ${AFYBROKER_SHA256:-} =~ ^[0-9a-f]{64}$ ]] || fail "AfyBroker 未提供有效摘要"
        if [[ -n ${fixtures:-} ]]; then
            cp "$fixtures/afybroker.jar" "$work/servers/afybroker.jar" 2>/dev/null || fail "AfyBroker 缺少启动包或无法读取"
        else
            mv "$work/afybroker.jar" "$work/servers/afybroker.jar" 2>/dev/null || fail "AfyBroker 启动包准备失败"
        fi
        [[ $(sha256sum "$work/servers/afybroker.jar" | cut -d' ' -f1) == "$AFYBROKER_SHA256" ]] || fail "AfyBroker 启动包摘要不符"
        hashes[afybroker]=$AFYBROKER_SHA256
        summary "AfyBroker 自备构建，SHA-256 为 $AFYBROKER_SHA256。"
    fi
    for mode in current previous; do run_case "$platform" "$mode"; done
done
