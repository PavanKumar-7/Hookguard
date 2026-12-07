export type StatsCardProps = {
  title: string
  value: number
}

export function StatsCard({ title, value }: StatsCardProps) {
  return (
    <article className="stats-card">
      <h2 className="stats-card__title">{title}</h2>
      <p className="stats-card__value">{value}</p>
    </article>
  )
}
