import {createHash} from 'node:crypto'
import {readFile} from 'node:fs/promises'
import {expect, test} from '@playwright/test'
import {createZip, filesFor, preset, presets} from '@wcpe/taboolib-starter'
import verified from '../static/starter-versions.json'

const starterVersions = verified.components

for (const id of presets) {
  test('下载 ' + id + ' 工程，与生成器预设一致', async ({page}) => {
    const config = preset(id)
    await page.goto('/starter/')
    await page.getByLabel('插件名称').fill(config.name)
    await expect(page.getByLabel('基础包名')).toHaveValue(config.packageName)
    await page.getByLabel('示例命令').fill(config.command)
    await page.getByRole('radio', {name: config.mode === 'shared' ? '共享模式' : '内嵌模式'}).check()
    await page.getByRole('switch', {name: '启用 IoC 依赖注入'}).setChecked(config.ioc)
    await expect(page.getByText(starterVersions.taboolib, {exact: true})).toBeVisible()
    await expect(page.getByText(starterVersions.plugin, {exact: true})).toBeVisible()
    if (config.mode === 'shared') {
      await expect(page.getByRole('link', {name: 'Provider ' + starterVersions.taboolib})).toBeVisible()
    }
    await page.getByRole('button', {name: '构建脚本'}).click()
    await expect(page.getByLabel('构建脚本内容')).toHaveText(String(filesFor(config, starterVersions)['build.gradle.kts']))
    const pending = page.waitForEvent('download')
    await page.getByRole('button', {name: '下载工程 ZIP'}).click()
    const download = await pending
    expect(download.suggestedFilename()).toBe(config.name + '.zip')
    const actual = await readFile(await download.path())
    expect(createHash('sha256').update(actual).digest('hex')).toBe(verified.projects[id])
    expect(actual.equals(Buffer.from(createZip(config, starterVersions)))).toBe(true)
    await expect(page.getByRole('status')).toHaveText('已生成 ' + config.name + '.zip')
  })
}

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
