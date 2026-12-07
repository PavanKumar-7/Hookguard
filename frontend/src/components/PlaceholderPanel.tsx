export type PlaceholderPanelProps = {
  title: string
  description: string
  plannedEndpoint: string
}

export function PlaceholderPanel({
  title,
  description,
  plannedEndpoint,
}: PlaceholderPanelProps) {
  return (
    <section className="placeholder-panel">
      <span className="placeholder-panel__badge">Upcoming Stage</span>
      <h2 className="placeholder-panel__title">{title}</h2>
      <p className="placeholder-panel__description">{description}</p>
      <p className="placeholder-panel__endpoint">
        Backend API ready: <code>{plannedEndpoint}</code>
      </p>
    </section>
  )
}
