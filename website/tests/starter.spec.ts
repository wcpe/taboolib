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
    await expect(match.first().locator('td')).toHaveText([label, c.taboolib + ' / ' + c.plugin, c.ioc + ' / ' + c.iocPlugin])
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
  const form = page.locator('form')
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
