import {expect, test, type Page} from '@playwright/test'

async function checkHeading(page: Page, text: string) {
  // 站点通过客户端路由更新地址，按片段定位实际标题。
  await expect.poll(() => page.evaluate(() => {
    const target = document.getElementById(decodeURIComponent(location.hash.slice(1)))
    return target?.closest('article') ? target.textContent : ''
  })).toContain(text)
}

test('手动接入与模块选型都能跳转到同一份 IoC 对比表', async ({page}) => {
  for (const [route, link] of [
    ['getting-started', '两套 IoC 的依赖和注解对照'],
    ['modules', 'Starter 的 IoC 选型表'],
  ]) {
    await page.goto('/docs/' + route + '/')
    await page.getByRole('link', {name: link, exact: true}).click()
    await expect(page).toHaveURL(/\/docs\/starter\/#/)
    await checkHeading(page, 'database-ioc')
    await expect(page.locator('article table').filter({hasText: 'taboolib.expansion.ioc.annotation.Component'})).toContainText('top.wcpe.taboolib.ioc.annotation.Service')
  }
})

test('共享迁移与正式版统计说明在窄屏可达', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  await page.goto('/docs/architecture/')
  await page.getByRole('link', {name: '共享插件迁移步骤', exact: true}).click()
  await checkHeading(page, '迁移到固定包名')
  await expect(page.locator('article table').filter({hasText: '历史回退包'}).first()).toContainText('kotlin2321x.coroutines181')
  await page.getByRole('link', {name: '统计说明', exact: true}).click()
  await checkHeading(page, 'Metrics')
  await expect(page.locator('article table').filter({hasText: '6.4.7、6.5.0、6.5.1'})).toContainText('尚未正式发布')
  await expect(page.locator('article')).toContainText('serverUUID')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})
