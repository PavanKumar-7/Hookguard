import { useState } from 'react'

const INITIAL_TOTAL_EVENTS = 0;

export function StatsDemo() {
  const [totalEvents, setTotalEvents] = useState<number>(INITIAL_TOTAL_EVENTS)

  function handleSimulateEvent() {
    setTotalEvents((previousCount) => previousCount + 1)
  }

  function handleReset() {
    setTotalEvents(INITIAL_TOTAL_EVENTS)
  }

  return (
    <section className="stats-demo" aria-label="Interactive state demonstration">
      <div className="stats-demo__info">
        <h2 className="stats-demo__title">Interactive State Demo</h2>
        <p className="stats-demo__label">
          Current Total Events:{' '}
          <strong className="stats-demo__value">{totalEvents}</strong>
        </p>
      </div>

      <div className="stats-demo__actions">
        <button
          type="button"
          className="btn btn--primary"
          onClick={handleSimulateEvent}
        >
          Simulate New Event
        </button>
        <button
          type="button"
          className="btn btn--secondary"
          onClick={handleReset}
        >
          Reset
        </button>
      </div>
    </section>
  )
}
