import {readFile} from 'node:fs/promises'
import {expect, test} from '@playwright/test'
import {createZip, preset, presets} from '@wcpe/taboolib-starter'

for (const id of presets) {
  test('下载 ' + id + ' 工程，与生成器预设一致', async ({page}) => {
    const config = preset(id)
    await page.goto('/starter/')
    await page.getByLabel('插件名称').fill(config.name)
    await expect(page.getByLabel('基础包名')).toHaveValue(config.packageName)
    await page.getByLabel('示例命令').fill(config.command)
    await page.getByRole('radio', {name: config.mode === 'shared' ? '共享模式' : '内嵌模式'}).check()
    await page.getByRole('switch', {name: '启用 IoC 依赖注入'}).setChecked(config.ioc)
    await page.getByRole('button', {name: '构建脚本'}).click()
    await expect(page.getByLabel('构建脚本内容')).toBeVisible()
    const pending = page.waitForEvent('download')
    await page.getByRole('button', {name: '下载工程 ZIP'}).click()
    const download = await pending
    expect(download.suggestedFilename()).toBe(config.name + '.zip')
    const actual = await readFile(await download.path())
    expect(actual.equals(Buffer.from(createZip(config)))).toBe(true)
    await expect(page.getByRole('status')).toHaveText('已生成 ' + config.name + '.zip')
  })
}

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
