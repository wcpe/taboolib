import {readFile} from 'node:fs/promises'
import {expect, test} from '@playwright/test'
import {createZip, filesFor, preset, presets, versions} from '@wcpe/taboolib-starter'
import type {VersionOverrides} from '@wcpe/taboolib-starter'

const loadStarterVersions = async (): Promise<VersionOverrides> =>
  JSON.parse(await readFile('static/starter-versions.json', 'utf8'))

for (const id of presets) {
  test('下载 ' + id + ' 工程，与生成器预设一致', async ({page}) => {
    const config = preset(id)
    const starterVersions = await loadStarterVersions()
    await page.goto('/starter/')
    await page.getByLabel('插件名称').fill(config.name)
    await expect(page.getByLabel('基础包名')).toHaveValue(config.packageName)
    await page.getByLabel('示例命令').fill(config.command)
    await page.getByRole('radio', {name: config.mode === 'shared' ? '共享模式' : '内嵌模式'}).check()
    await page.getByRole('switch', {name: '启用 IoC 依赖注入'}).setChecked(config.ioc)
    await expect(page.getByText(starterVersions.taboolib!, {exact: true})).toBeVisible()
    await expect(page.getByText(starterVersions.plugin!, {exact: true})).toBeVisible()
    if (config.mode === 'shared') {
      await expect(page.getByRole('link', {name: 'Provider ' + starterVersions.taboolib!})).toBeVisible()
    }
    await page.getByRole('button', {name: '构建脚本'}).click()
    await expect(page.getByLabel('构建脚本内容')).toBeVisible()
    const pending = page.waitForEvent('download')
    await page.getByRole('button', {name: '下载工程 ZIP'}).click()
    const download = await pending
    expect(download.suggestedFilename()).toBe(config.name + '.zip')
    const actual = await readFile(await download.path())
    expect(actual.equals(Buffer.from(createZip(config, starterVersions)))).toBe(true)
    await expect(page.getByRole('status')).toHaveText('已生成 ' + config.name + '.zip')
  })
}

test('按次覆盖四项版本且不修改默认版本', () => {
  const project = preset('shared-ioc')
  const overrides: VersionOverrides = {
    taboolib: '9.9.9', plugin: '8.8.8', ioc: '7.7.7', iocPlugin: '6.6.6',
  }
  const overridden = filesFor(project, overrides)
  const defaults = filesFor(project)
  expect(String(overridden['README.md'])).toContain('TabooLib 9.9.9')
  expect(String(overridden['build.gradle.kts'])).toContain('id("top.wcpe.taboolib") version "8.8.8"')
  expect(String(overridden['gradle.properties'])).toContain('iocVersion=7.7.7')
  expect(String(defaults['README.md'])).toContain('TabooLib ' + versions.taboolib)
  expect(String(defaults['build.gradle.kts'])).toContain('id("top.wcpe.taboolib") version "' + versions.plugin + '"')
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
