import {expect, test} from '@playwright/test'

test('连续中文查询可从首页打开任务链指南', async ({page}) => {
  await page.goto('/')
  await page.locator('input[type=search]').fill('任务链')
  await page.locator('.ds-dropdown-menu a[href="/docs/modules/submit-chain/"]').click()
  await expect(page).toHaveURL('/docs/modules/submit-chain/')
  await expect(page.getByRole('heading', {level: 1})).toHaveText('协程任务链')
})

test('窄屏搜索按章节去重并可跳到正文', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  await page.goto('/docs/overview/')
  const input = page.locator('input[type=search]')
  await expect(input).toBeEnabled()
  await expect(input).toHaveAttribute('placeholder', '搜索文档')
  await input.fill('玩家数据')

  const results = page.locator('.ds-dropdown-menu a')
  const target = '/docs/modules/database-ioc/#创建玩家数据'
  const section = page.locator(`.ds-dropdown-menu a[href="${target}"]`)
  await expect(section).toBeVisible()
  const links = await results.evaluateAll(items => items.map(item => item.getAttribute('href')))
  expect(new Set(links).size).toBe(links.length)

  await section.click()
  await expect(page).toHaveURL(target)
  await expect(page.locator('#创建玩家数据')).toBeInViewport()
})
