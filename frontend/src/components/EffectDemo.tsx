import { useEffect, useState } from 'react'

export function EffectDemo() {
  const [message, setMessage] = useState<string>('Loading...')

  useEffect(() => {
    setMessage('HookGuard is running!')
  }, [])

  return (
    <section className="effect-demo" aria-label="Lifecycle effect demonstration">
      <h2 className="effect-demo__title">Lifecycle Effect Demo</h2>
      <p className="effect-demo__message">{message}</p>
    </section>
  )
}
