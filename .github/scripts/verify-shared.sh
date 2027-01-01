#!/usr/bin/env bash
# 执行本轮发布的固定场景。只在摘要中输出场景标识、状态和原因。
set -euo pipefail
umask 077
work=$(realpath "$1")
IFS=$'\t' read -r version revision previous count < "$work/manifest.tsv"
candidate=$(sha256sum "$work/manifest.tsv" | cut -d' ' -f1)
repo="$work/repo"
provider="$repo/top/wcpe/taboolib/provider/$version/provider-$version.jar"
attachment="$work/TabooLibProvider-$version.jar"
cp "$provider" "$attachment"
summary() {
    echo "$1"
    if [[ -n ${GITHUB_STEP_SUMMARY:-} ]]; then echo "$1" >> "$GITHUB_STEP_SUMMARY"; fi
}
summary "候选版本 $version，提交 $revision，模块 $count 个，清单 SHA-256 为 $candidate。"
summary "Provider SHA-256 为 $(sha256sum "$attachment" | cut -d' ' -f1)。"
summary "上一正式版消费者为 $previous。玩家场景验证入服与重连，无人服不执行客户端交互，代理不执行游戏服检查。"
mkdir -p "$work/logs"
flags=(--console=plain --warn --max-workers=3)
if [[ -n ${REHEARSAL_FIXTURES:-} ]]; then
    fixtures=$(realpath "$REHEARSAL_FIXTURES")
    flags+=(--offline "-PfixtureRepo=$fixtures/repository")
else
    for task in prepareE2eFull1201 prepareE2eFoliaThreadModel; do
        ./gradlew ":e2e:harness:$task" "${flags[@]}" "-Pversion=$version" > "$work/logs/$task.log" 2>&1 || {
            summary "未完成：测试服环境准备失败，阻断发布。"
            exit 1
        }
    done
fi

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
    if [[ -n ${fixtures:-} ]]; then
        if [[ ! -s $fixtures/$platform.jar ]]; then summary "$scene 未执行：缺少服务端。"; return 1; fi
        args+=("-PserverJar=$fixtures/$platform.jar" "-PmcbotBin=$fixtures/mcbot")
    elif [[ $platform == afybroker ]]; then
        args+=("-PserverJar=$work/afybroker.jar")
    fi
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
    if [[ $platform == afybroker && -z ${fixtures:-} ]]; then
        if [[ ! -s "$work/afybroker.jar" ]]; then
            summary "AfyBroker 未执行：仓库未配置启动包及摘要，不计通过。"
            echo '未配置启动包' > "$work/runs/afybroker.skip"
            continue
        fi
    fi
    for mode in current previous; do run_case "$platform" "$mode"; done
done
