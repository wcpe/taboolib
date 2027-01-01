import {expect, test} from '@playwright/test'

test('从入门示例进入双包说明和多模块配置', async ({page}) => {
  await page.goto('/docs/getting-started/')
  await page.locator('article').getByRole('link', {name: 'Gradle DSL 配置参考'}).click()
  await expect(page).toHaveURL('/docs/gradle-dsl/')
  const article = page.locator('article')
  await article.getByRole('link', {name: '一次构建两个包', exact: true}).click()
  await expect(page.locator('#一次构建两个包')).toBeInViewport()
  await expect(article.getByText('build/libs/Greeting-1.0.0-embedded.jar', {exact: true})).toBeVisible()
  await article.getByRole('link', {name: '多模块与复合构建', exact: true}).click()
  await expect(page).toHaveURL('/docs/gradle-projects/')
  await expect(page.getByRole('heading', {level: 1})).toHaveText('多模块与复合构建')
})

test('手机上搜索复合构建并定位依赖替换', async ({page}) => {
  await page.setViewportSize({width: 390, height: 844})
  await page.goto('/')
  const search = page.locator('input[type=search]')
  await expect(search).toBeEnabled()
  await search.fill('复合构建依赖替换')
  const target = '/docs/gradle-projects/#复合构建依赖替换'
  await page.locator(`.ds-dropdown-menu a[href="${target}"]`).click()
  await expect(page).toHaveURL(target)
  await expect(page.locator('#复合构建依赖替换')).toBeInViewport()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})
