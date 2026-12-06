import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { DemoNotice } from './DemoNotice'

describe('DemoNotice', () => {
  it('says the booking is practice and links to the real listing, safely', () => {
    render(<DemoNotice event={{ sourceName: 'Ticketmaster', sourceUrl: 'https://www.ticketmaster.ca/event/1' }} />)
    expect(screen.getByText('Demo booking, not a real ticket')).toBeInTheDocument()
    const link = screen.getByRole('link', { name: /Ticketmaster/ })
    expect(link).toHaveAttribute('href', 'https://www.ticketmaster.ca/event/1')
    expect(link).toHaveAttribute('rel', 'noopener noreferrer')
    expect(link).toHaveAttribute('target', '_blank')
  })

  it('still warns when there is no link, and shows nothing for an event made here', () => {
    const { rerender } = render(<DemoNotice event={{ sourceName: 'Ticketmaster' }} />)
    expect(screen.getByText('Demo booking, not a real ticket')).toBeInTheDocument()
    expect(screen.queryByRole('link')).toBeNull()
    rerender(<DemoNotice event={{}} />)
    expect(screen.queryByText('Demo booking, not a real ticket')).toBeNull()
  })
})
