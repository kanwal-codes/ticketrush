import type { EventDetail } from '../api/types'
import { Notice } from './Notice'

/** Shown on an event copied from another seller's listing: booking it here is practice, never a real ticket. */
export function DemoNotice({ event }: { event: Pick<EventDetail, 'sourceName' | 'sourceUrl'> }) {
  if (!event.sourceName) return null
  return (
    <Notice tone="info" compact title="Demo booking, not a real ticket">
      This event is copied from a real listing. Booking here is practice, and nothing you buy is valid anywhere.
      {event.sourceUrl && (
        <>
          {' '}
          The real tickets are on{' '}
          <a href={event.sourceUrl} target="_blank" rel="noopener noreferrer">
            {event.sourceName}
            <span className="visually-hidden"> (opens in a new tab)</span>
          </a>
          .
        </>
      )}
    </Notice>
  )
}
