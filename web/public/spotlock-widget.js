(() => {
  const source = document.currentScript?.src
  if (!source || customElements.get('spotlock-booking')) return
  const origin = new URL(source).origin

  class SpotlockBooking extends HTMLElement {
    connectedCallback() {
      const slug = this.getAttribute('business') || ''
      const offering = this.getAttribute('offering')
      if (!/^[a-z0-9]+(-[a-z0-9]+)*$/.test(slug)) return
      if (offering && !/^[a-f0-9-]{36}$/i.test(offering)) return
      const link = document.createElement('a')
      link.href = new URL('/' + slug + (offering ? '/' + offering : ''), origin).href
      link.target = '_blank'
      link.rel = 'noopener noreferrer'
      link.textContent = this.getAttribute('label') || 'Book a spot'
      link.style.cssText = 'display:inline-block;background:#134e4a;color:white;padding:14px 22px;border-radius:12px;font:600 16px system-ui;text-decoration:none'
      this.replaceChildren(link)
    }
  }

  customElements.define('spotlock-booking', SpotlockBooking)
})()
