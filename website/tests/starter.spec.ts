import {createHash} from 'node:crypto'
import {readFile} from 'node:fs/promises'
import {expect, test} from '@playwright/test'
import {createZip, filesFor, preset, presets} from '@wcpe/taboolib-starter'
import history from '../static/starter-compatibility.json'
import {catalog} from '../scripts/starter-catalog.mjs'
import verified from '../static/starter-versions.json'

const starterVersions = verified.components
const rows = catalog(verified, history)
const available = rows.filter(row => row.available)

for (const [index, {entry}] of available.entries()) {
  for (const id of presets) {
    test('下载组合 ' + (index + 1) + ' 的 ' + id + ' 工程，与验收记录一致', async ({page}) => {
      const starterVersions = entry.components
      const config = preset(id)
      await page.goto('/starter/')
      const combo = page.getByRole('combobox', {name: '版本组合'})
      await expect(combo).toHaveValue('0')
      await combo.selectOption(String(index))
      await page.getByLabel('插件名称').fill(config.name)
      await expect(page.getByLabel('基础包名')).toHaveValue(config.packageName)
      await page.getByLabel('示例命令').fill(config.command)
      await page.getByRole('radio', {name: config.mode === 'shared' ? '共享模式' : '内嵌模式'}).check()
      await page.getByRole('switch', {name: '启用 IoC 依赖注入'}).setChecked(config.ioc)
      await expect(page.getByText(starterVersions.taboolib, {exact: true})).toBeVisible()
      await expect(page.getByText(starterVersions.plugin, {exact: true})).toBeVisible()
      const summary = page.getByRole('complementary', {name: '工程预览'})
      const ioc = summary.locator('dl div').filter({has: page.getByText('IoC', {exact: true})})
      if (config.ioc) await expect(ioc.locator('dd')).toHaveText(starterVersions.ioc)
      else await expect(ioc).toHaveCount(0)
      if (config.mode === 'shared') {
        const provider = page.getByRole('link', {name: 'Provider ' + starterVersions.taboolib})
        await expect(provider).toHaveAttribute('href', 'https://github.com/wcpe/taboolib/releases/download/v' +
          starterVersions.taboolib + '/TabooLibProvider-' + starterVersions.taboolib + '.jar')
        if (starterVersions.taboolib.startsWith('6.4.')) {
          await expect(page.getByText('旧共享包使用版本化包名', {exact: false})).toBeVisible()
        }
      } else {
        await expect(page.getByRole('link', {name: /^Provider /})).toHaveCount(0)
      }
      await page.getByRole('button', {name: '构建脚本'}).click()
      await expect(page.getByLabel('构建脚本内容')).toHaveText(String(filesFor(config, starterVersions)['build.gradle.kts']))
      const pending = page.waitForEvent('download')
      await page.getByRole('button', {name: '下载工程 ZIP'}).click()
      const download = await pending
      expect(download.suggestedFilename()).toBe(config.name + '.zip')
      const actual = await readFile(await download.path())
      expect(createHash('sha256').update(actual).digest('hex')).toBe(entry.projects[id])
      expect(actual.equals(Buffer.from(createZip(config, starterVersions)))).toBe(true)
      await expect(page.getByRole('status')).toHaveText('已生成 ' + config.name + '.zip')
    })
  }
}

test('兼容表和生成器共用实测清单，窄屏切换和重置保留正确的依赖', async ({page}) => {
  await page.setViewportSize({width: 360, height: 800})
  await page.goto('/starter/')
  const combo = page.getByRole('combobox', {name: '版本组合'})
  await expect(combo.getByRole('option')).toHaveCount(available.length)
  await combo.selectOption(String(available.length - 1))
  await page.getByRole('button', {name: '重置'}).click()
  await expect(combo).toHaveValue('0')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.getByRole('link', {name: '兼容与升级说明'}).click()
  await expect(page).toHaveURL(/\/docs\/compatibility\/$/)
  const records = page.locator('article .starter-matrix tbody tr')
  await expect(records).toHaveCount(rows.length)
  for (const {entry, label} of rows) {
    const {components: c, toolchain: t} = entry
    const context = 'Starter ' + entry.starter.version + ' · Paper ' + entry.paper +
      ' · JDK ' + t.jdk + ' · Gradle ' + t.gradle + ' · Kotlin ' + t.kotlin + ' · 协程 ' + t.coroutines
    const group = page.locator('article p').filter({hasText: context}).locator('+ table')
    const match = group.locator('tbody tr').filter({hasText: c.taboolib + ' / ' + c.plugin})
      .filter({hasText: c.ioc + ' / ' + c.iocPlugin})
    await expect(match.locator('td')).toHaveText([label, c.taboolib + ' / ' + c.plugin, c.ioc + ' / ' + c.iocPlugin])
  }
  expect(await records.first().locator('td').evaluateAll(cells => cells.every(c => c.clientHeight < 50))).toBe(true)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('手动接入与四种预设使用同一份推荐清单', async ({page}) => {
  await page.goto('/docs/starter/')
  const table = page.locator('article table').first()
  for (const value of [...Object.values(starterVersions), ...Object.values(verified.toolchain)]) {
    await expect(table).toContainText(value)
  }
  await page.goto('/docs/getting-started/')
  const build = page.locator('article pre').filter({hasText: 'frameworkVersion'})
  await expect(build).toContainText('jvmToolchain(' + verified.toolchain.jdk + ')')
  await expect(build).toContainText('frameworkVersion = "' + starterVersions.taboolib + '"')
  await expect(build).toContainText('id("top.wcpe.taboolib") version "' + starterVersions.plugin + '"')
  await expect(build).toContainText('kotlin("jvm") version "' + verified.toolchain.kotlin + '"')
  await expect(build).toContainText('coroutinesVersion = "' + verified.toolchain.coroutines + '"')
  const jar = 'TabooLibProvider-' + starterVersions.taboolib + '.jar'
  await expect(page.locator('article').getByRole('link', {name: jar})).toHaveAttribute('href',
    'https://github.com/wcpe/taboolib/releases/download/v' + starterVersions.taboolib + '/' + jar)
})

test('窄屏下保留自定义包名、阻止非法路径并支持重置', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  await page.goto('/starter/')
  const form = page.getByRole('form', {name: '创建插件'})
  await form.getByLabel('基础包名').fill('dev.example.custom')
  await form.getByLabel('插件名称').fill('SkyGarden')
  await expect(form.getByLabel('基础包名')).toHaveValue('dev.example.custom')
  await form.getByLabel('插件名称').fill('../bad')
  await expect(form.getByLabel('插件名称')).toHaveAttribute('aria-invalid', 'true')
  await expect(form.getByRole('button', {name: '下载工程 ZIP'})).toBeDisabled()
  await form.getByRole('button', {name: '重置'}).click()
  await expect(form.getByLabel('基础包名')).toHaveValue('dev.example.myplugin')
  await expect(form.getByRole('button', {name: '下载工程 ZIP'})).toBeEnabled()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

for (const width of [1280, 360]) {
  test('脚本延迟时保护表单，就绪后两种模式下载与预览一致 · ' + width, async ({page}) => {
    await page.setViewportSize({width, height: 900})
    let resume!: () => void
    const scripts = new Promise<void>(resolve => { resume = resolve })
    await page.route('**/*', async route => {
      if (route.request().resourceType() === 'script') await scripts
      await route.continue()
    })
    const form = page.getByRole('form', {name: '创建插件'})
    const embedded = form.getByRole('radio', {name: '内嵌模式'})
    const shared = form.getByRole('radio', {name: '共享模式'})
    const ioc = form.getByRole('switch')
    const combo = form.getByLabel('版本组合')
    const download = form.getByRole('button', {name: '下载工程 ZIP'})
    try {
      await page.goto('/starter/', {waitUntil: 'commit'})
      await expect(embedded).toBeVisible()
      const initialIoc = await ioc.isChecked()
      // 跳过 Playwright 的就绪等待，直接在静态控件的位置点击。
      await embedded.click({force: true})
      await ioc.click({force: true})
      await expect(shared).toBeChecked()
      await expect(form).toHaveAttribute('aria-busy', 'true')
      await expect(ioc).toBeChecked({checked: initialIoc})
      await expect(form.locator('input:enabled, select:enabled, button:enabled')).toHaveCount(0)
    } finally {
      resume()
    }

    await expect(download).toBeEnabled()
    await expect(form).toHaveAttribute('aria-busy', 'false')
    await expect(shared).toBeChecked()
    await expect(combo).toHaveValue('0')
    await form.getByRole('button', {name: '构建脚本'}).click()
    for (const [id, index] of [['embedded', available.length - 1], ['shared-ioc', 0]] as const) {
      const project = preset(id)
      const {components, projects} = available[index].entry
      await combo.selectOption(String(index))
      await form.getByLabel('插件名称').fill(project.name)
      await form.getByLabel('示例命令').fill(project.command)
      const radio = project.mode === 'shared' ? shared : embedded
      await radio.check()
      await ioc.setChecked(project.ioc)
      await expect(combo).toHaveValue(String(index))
      await expect(ioc).toBeChecked({checked: project.ioc})
      await expect(radio).toBeChecked()
      await expect(form.locator('label[data-active="true"] input')).toHaveValue(project.mode)
      await expect(form.getByLabel('构建脚本内容')).toHaveText(String(filesFor(project, components)['build.gradle.kts']))
      const provider = form.getByRole('link', {name: /^Provider /})
      if (project.mode === 'shared') await expect(provider).toHaveText('Provider ' + components.taboolib)
      else await expect(provider).toHaveCount(0)
      const pending = page.waitForEvent('download')
      if (project.mode === 'embedded') await download.click()
      else await form.getByLabel('示例命令').press('Enter')
      const bytes = await readFile(await (await pending).path())
      expect(createHash('sha256').update(bytes).digest('hex')).toBe(projects[id])
    }
  })
}

test.describe('脚本未运行时的隐私保护', () => {
  test.use({javaScriptEnabled: false})
  for (const action of ['点击', '回车']) {
    test(action + '下载不会把填写内容提交到站点', async ({page}) => {
      await page.goto('/starter/')
      const requests: string[] = []
      const icon = new URL('/img/logo.svg', page.url()).href
      await page.route('**/*', route => {
        const request = route.request()
        // Chromium 有时会在页面加载后才请求站点图标。只放行这个固定地址的无参数资源请求。
        if (request.url() === icon && request.method() === 'GET' && !request.isNavigationRequest() &&
            !request.postData()) return route.continue()
        requests.push(request.method())
        return route.abort()
      })
      const author = page.getByLabel('作者')
      const button = page.getByRole('button', {name: '下载工程 ZIP'})
      await expect(author).toBeDisabled()
      await expect(button).toBeDisabled()
      expect(await button.evaluate(el => (el as HTMLButtonElement).form === null)).toBe(true)
      if (action === '回车') {
        await author.click({force: true})
        await page.keyboard.press('Enter')
      } else await button.click({force: true})
      await expect(page).toHaveURL(/\/starter\/$/)
      expect(requests).toEqual([])
    })
  }
})

test('回车仍可在浏览器内生成 ZIP', async ({page}) => {
  await page.goto('/starter/')
  await page.getByLabel('插件名称').fill('ExamplePlugin')
  const pending = page.waitForEvent('download')
  await page.getByLabel('作者').press('Enter')
  expect((await pending).suggestedFilename()).toBe('ExamplePlugin.zip')
  await expect(page).toHaveURL(/\/starter\/$/)
})
