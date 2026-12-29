import { mount } from '@vue/test-utils'
import { beforeEach, expect, it, vi } from 'vitest'
import SourcePdf from '../src/components/SourcePdf.vue'
import type { Side } from '../src/types'

const rendering = vi.hoisted(() => ({ active: 0, collisions: 0, started: 0 }))
vi.mock('pdfjs-dist', () => ({
  GlobalWorkerOptions: {},
  Util: { transform: (_viewport: number[], item: number[]) => item },
  getDocument: () => ({
    destroy: async () => {},
    promise: Promise.resolve({
      numPages: 2,
      getPage: async (number: number) => ({
        getViewport: ({ scale }: { scale: number }) => ({
          width: 600 * scale,
          height: 800 * scale,
          scale,
          transform: [],
        }),
        getTextContent: async () => ({
          items: [
            {
              str: `合同第${number}页需要核对的完整条款`,
              transform: [14, 0, 0, 14, 30, 100],
              width: 210,
              fontName: 'test',
            },
          ],
          styles: { test: { ascent: 1.069, descent: -0.293 } },
        }),
        render: ({ canvas }: { canvas: HTMLCanvasElement }) => {
          if (rendering.active) {
            rendering.collisions++
            throw new Error('Canvas still owned by the previous render')
          }
          rendering.active = number
          rendering.started++
          let reject!: (error: Error) => void
          let finish: ReturnType<typeof setTimeout>
          const promise = new Promise<void>((resolve, fail) => {
            reject = fail
            finish = setTimeout(() => {
              rendering.active = 0
              canvas.dataset.renderedPage = String(number)
              resolve()
            }, 60)
          })
          let cancelled = false
          return {
            promise,
            cancel: () => {
              if (cancelled || rendering.active !== number) return
              cancelled = true
              clearTimeout(finish)
              // Simulate PDF.js still releasing a cancelled canvas asynchronously.
              setTimeout(() => {
                rendering.active = 0
                reject(
                  Object.assign(new Error('cancelled'), { name: 'RenderingCancelledException' }),
                )
              }, 20)
            },
          }
        },
      }),
    }),
  }),
}))

function target(number: number): Side {
  const text = `合同第${number}页需要核对的完整条款`
  return { line: 1, text, spans: [{ kind: 'DELETE', text, start: 0, end: text.length }] }
}
beforeEach(() => Object.assign(rendering, { active: 0, collisions: 0, started: 0 }))

it('waits for cancelled canvas work and shows only the latest navigation request', async () => {
  const wrapper = mount(SourcePdf, {
    props: { url: '/synthetic.pdf', target: target(1), tone: 'left', locationRequest: 0 },
    global: { stubs: { 'el-button': { template: '<button><slot /></button>' } } },
  })
  const settled = () =>
    expect(wrapper.get('.original-page-scroll').attributes('aria-busy')).toBe('false')
  try {
    await vi.waitFor(() => {
      expect(wrapper.get('canvas').attributes('data-rendered-page')).toBe('1')
      settled()
    })
    await wrapper.setProps({ target: target(2), locationRequest: 1 })
    await vi.waitFor(() => expect(rendering.active).toBe(2))
    await wrapper.setProps({ target: target(1), locationRequest: 2 })
    await vi.waitFor(() => {
      settled()
      expect(rendering.started).toBeGreaterThanOrEqual(3)
    })
    expect(rendering.collisions).toBe(0)
    expect(wrapper.get('canvas').attributes('data-rendered-page')).toBe('1')
    expect((wrapper.get('input').element as HTMLInputElement).value).toBe('1')
    expect(wrapper.find('.preview-error').exists()).toBe(false)
    expect(wrapper.findAll('.original-marks rect')).toHaveLength(1)
  } finally {
    wrapper.unmount()
  }
})
