import React from 'react'
import Head from '@docusaurus/Head'
import Layout from '@theme/Layout'
import Link from '@docusaurus/Link'
import styles from './index.module.css'

const guides = [
  {
    title: '开发第一个插件',
    detail: '配置 Gradle，编写 Kotlin 入口，再把插件装到 Paper 上验证。',
    to: '/docs/getting-started/',
    icon: 'm7 7-5 5 5 5m10-10 5 5-5 5M14 4l-4 16',
  },
  {
    title: '部署共享 Provider',
    detail: '让多个插件共用框架，核对运行时版本并排查启动问题。',
    to: '/docs/provider/',
    icon: 'M3 4h18v6H3zM3 14h18v6H3zM7 7h1m-1 10h1',
  },
  {
    title: '了解框架架构',
    detail: '从模块加载到 Folia 线程调度，了解平台适配的工作原理。',
    to: '/docs/architecture/',
    icon: 'm12 2 10 5-10 5L2 7zm-10 10 10 5 10-5M2 17l10 5 10-5',
  },
]

export default function Home() {
  return (
    <Layout>
      <Head>
        <title>TabooLib · Minecraft 跨平台插件开发框架</title>
        <meta name="description" content="使用 TabooLib 开发 Kotlin 和 Java 服务端插件，按需选择模块，使用 Provider 部署共享框架。" />
      </Head>
      <main className={styles.home}>
        <div className={styles.intro}>
          <div>
            <h1>TabooLib</h1>
            <p className={styles.subtitle}>Minecraft 跨平台插件开发框架</p>
            <p className={styles.detail}>
              用 Kotlin 或 Java 编写插件。以统一的接口处理命令、事件与任务调度，适配 Bukkit、Folia、BungeeCord、Velocity 和 AfyBroker。
            </p>
            <div className={styles.actions}>
              <Link className="button button--primary" to="/starter/">创建插件 <span aria-hidden="true">→</span></Link>
              <Link className={'button ' + styles.download} to="/docs/getting-started/">快速开始</Link>
              <Link className={'button ' + styles.download} href="https://github.com/wcpe/taboolib/releases/latest">下载 Provider</Link>
            </div>
          </div>
          <img src="/img/layers.svg" width="580" height="430" className={styles.layers} alt="" />
        </div>
        <nav className={styles.guides} aria-label="常用指南">
          {guides.map(({title, detail, to, icon}) => (
            <Link key={to} to={to} className={styles.card}>
              <svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
                <path d={icon} />
              </svg>
              <h2>{title}</h2>
              <p>{detail}</p>
            </Link>
          ))}
        </nav>
      </main>
    </Layout>
  )
}
