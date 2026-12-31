// 以实际的 tar 头和数据块在内存中构造普通文件、重复条目和符号链接。
import {Header} from 'tar'

export function archive(entries) {
  const blocks = []
  for (const [path, content, linkpath] of entries) {
    const data = Buffer.from(content)
    const header = new Header({path, type: linkpath ? 'SymbolicLink' : 'File', size: data.length, linkpath})
    header.encode()
    blocks.push(header.block, data, Buffer.alloc((512 - data.length % 512) % 512))
  }
  return Buffer.concat([...blocks, Buffer.alloc(1024)])
}
