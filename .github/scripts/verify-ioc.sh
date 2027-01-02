#!/usr/bin/env bash
# 在同一次构建产出的 Provider 上验证两种加载顺序。只输出白名单内的回执字段。
set -euo pipefail
umask 077
mkdir -p .tmp
work=$(mktemp -d "$PWD/.tmp/shared-ioc.XXXXXXXX")
summary() {
    echo "$1"
    if [[ -n ${GITHUB_STEP_SUMMARY:-} ]]; then echo "$1" >> "$GITHUB_STEP_SUMMARY"; fi
}
fail() {
    summary "$1"
    exit 1
}

flags=(--console=plain --warn --max-workers=3 --no-daemon)
IFS=$'\t' read -r build hash url < <(awk -F '\t' '$1 == "paper" {print $2 "\t" $3 "\t" $4}' build-tools/release/servers.tsv)
[[ $build =~ ^1\.20\.1-[0-9]+$ && $hash =~ ^[a-f0-9]{64}$ && $url == https://* ]] || fail 'Paper 启动包清单无效。'
if [[ $# == 0 ]]; then
    ./gradlew :e2e:harness:prepareE2eFull1201 "${flags[@]}" > "$work/prepare.log" 2>&1 ||
        fail '双容器回归未执行，测试服准备失败。'
    set -- provider/build/libs/TabooLibProvider-*.jar
    [[ $# == 1 ]] || fail '无法确定本轮 Provider。'
    seed="$PWD/e2e/harness/build/mc-testkit/run-v1201"
    server="$work/paper.jar"
    curl -q --proto '=https' --proto-redir '=https' --fail --silent --location --max-time 180 --retry 2 \
        -A "TabooLib-IoC/1.0 (https://github.com/wcpe/taboolib)" "$url" -o "$server" ||
        fail '下载 Paper 启动包失败。'
elif [[ $# == 3 ]]; then
    # 本地复验允许显式指定 Provider、种子和服务端启动包。
    seed=$(realpath "$2" 2>/dev/null) || fail '无法定位测试种子。'
    server=$(realpath "$3" 2>/dev/null) || fail '无法定位 Paper 启动包。'
else
    fail '需要同时指定 Provider、种子和 Paper 启动包。'
fi
[[ -f "$1" && -f "$seed/eula.txt" ]] || fail '缺少 Provider 或测试种子。'
[[ -f "$server" && $(sha256sum "$server" | cut -d' ' -f1) == "$hash" ]] || fail 'Paper 启动包摘要不符。'
flags+=("-PproviderJar=$(realpath "$1")" "-Pseed=$seed" "-PserverJar=$server" -Pplatform=paper)

summary "## Paper $build 双 IoC 插件隔离"
pluginKey='^Ioc(Alpha|Beta)\.(load|created|enable|framework|condition|ready|cross|released|survived|disable|destroyed|cleared)$'
roundKey='^(complete|loadOrder|enableOrder|crossOrder|disableOrder|execution|exit|portReleased|status)$'
for first in IocAlpha IocBeta; do
    summary "### $first 先加载"
    result=0
    ./gradlew -p e2e/shared-provider sharedProviderE2e "${flags[@]}" "-PiocFirst=$first" \
        "-PrunRoot=$work/$first" > "$work/$first.log" 2>&1 || result=1
    for round in 1 2; do
        reports=("$work/$first"/run-*/results-"$round"/result.properties)
        if [[ ${#reports[@]} != 1 || ! -f ${reports[0]} ]]; then
            summary "第 $round 轮缺少唯一回执。"
            result=1
            continue
        fi
        summary "第 $round 轮"
        grep -Fxq "first=$first" "${reports[0]}" || result=1
        while IFS='=' read -r key value; do
            if [[ ( $key =~ $pluginKey || $key =~ $roundKey ) && $value =~ ^(PASS|FAIL)$ ]]; then
                summary "- $key  $value"
                if [[ $value == FAIL ]]; then result=1; fi
            fi
        done < "${reports[0]}"
        grep -Fxq 'status=PASS' "${reports[0]}" || result=1
    done
    [[ $result == 0 ]] || fail '双容器构建、启动或回执校验失败。'
done
