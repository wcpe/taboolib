import {expect, test} from '@playwright/test'
import {sections} from '../navigation'

test('搜索索引和目录中的每个章节链接都有对应的静态标题', async ({page}) => {
  await page.goto('/')
  const paths = sections.flatMap(section => section.pages.map(({slug}) => `/docs/${slug}/`))
  // 直接解析未激活的静态页面，避免 React 恢复页面时修正受损的标题。
  const broken = await page.evaluate(async paths => {
    const index = await fetch('/search-doc.json')
    if (!index.ok) throw new Error(`无法读取搜索索引，状态码 ${index.status}`)
    const {searchDocs}: {searchDocs: {url: string}[]} = await index.json()
    const targets = searchDocs.map(({url}) => new URL(url, location.origin))
    const problems: string[] = []
    for (const path of paths) {
      const response = await fetch(path)
      if (!response.ok) throw new Error(`无法读取 ${path}，状态码 ${response.status}`)
      const doc = new DOMParser().parseFromString(await response.text(), 'text/html')
      const anchors = targets.filter(url => url.pathname === path).map(url => url.hash)
      if (!anchors.length) problems.push(`${path} 未收录到搜索索引`)
      for (const link of Array.from(doc.querySelectorAll<HTMLAnchorElement>('a[href^="#"]'))) {
        anchors.push(link.hash)
      }
      for (const hash of new Set(anchors)) {
        if (hash && !doc.getElementById(decodeURIComponent(hash.slice(1)))) {
          problems.push(`${path}${decodeURIComponent(hash)}`)
        }
      }
    }
    return problems
  }, paths)
  expect(broken).toEqual([])
})
