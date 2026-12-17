// @ts-check

/**
 * Coalesces work triggered by high-frequency events into one callback per animation frame.
 * @param {() => void} callback
 */
export function createRafScheduler(callback) {
  /** @type {(() => void) | null} */
  let cancelPending = null
  return {
    schedule() {
      if (cancelPending) return
      const run = () => {
        cancelPending = null
        callback()
      }
      if (typeof window !== 'undefined' && typeof window.requestAnimationFrame === 'function') {
        const id = window.requestAnimationFrame(run)
        cancelPending = () => { window.cancelAnimationFrame(id) }
      } else {
        const id = setTimeout(run, 0)
        cancelPending = () => { clearTimeout(id) }
      }
    },
    cancel() {
      cancelPending?.()
      cancelPending = null
    }
  }
}
