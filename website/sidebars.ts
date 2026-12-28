import {sections} from './navigation'

export default {
  guides: sections.map(({label, pages}) => ({
    type: 'category',
    label,
    collapsed: false,
    items: pages.map(({file, label}) => ({
      type: 'doc',
      id: file.replace(/\.md$/, ''),
      label,
    })),
  })),
}
