#!/usr/bin/env bash
# 预演副本、跨作业传递的文件和从 Release 回读的附件共用同一项校验。
set -euo pipefail
if [[ ! -s $1 || ! $2 =~ ^[a-f0-9]{64}$ || $(sha256sum "$1" | cut -d' ' -f1) != "$2" ]]; then
    echo '::error::提供者附件缺失或摘要不一致，不能确认交付。'
    exit 1
fi
