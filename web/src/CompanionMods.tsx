import type { RegistrySnapshot } from './types'

const companions = {
  everycomp: { name: 'Every Compat (Wood Good)', slug: 'every-compat' },
  stonezone: { name: 'Stone Zone', slug: 'stone-zone' },
  framedblocks: { name: 'FramedBlocks', slug: 'framedblocks' },
  almostunified: { name: 'Almost Unified', slug: 'almostunified' },
  polymorph: { name: 'Polymorph', slug: 'polymorph' },
  lmft: { name: 'LMFT', slug: 'lmft' },
} as const

type CompanionId = keyof typeof companions
type Game = Pick<RegistrySnapshot, 'mcVersion' | 'loader'>

export function CompanionLink({ id, game }: { id: CompanionId; game: Game }) {
  const { name, slug } = companions[id]
  const query = new URLSearchParams({ g: game.mcVersion, l: game.loader.toLowerCase() })
  return <a href={`https://modrinth.com/mod/${slug}/versions?${query}`} target="_blank" rel="noreferrer">
    {name} <span aria-hidden="true">↗</span>
  </a>
}

export function CompanionMods({ game, installed, error, onRetry }: {
  game: Game | null
  installed: ReadonlySet<string>
  error: string
  onRetry: () => void
}) {
  const ids = (Object.keys(companions) as CompanionId[]).filter(id => id !== 'lmft' || installed.has(id))
  return <section className="companion-mods" aria-labelledby="companion-mods-heading">
    <h2 id="companion-mods-heading">Companion Mods</h2>
    {game ? <ul>
      {ids.map(id => <li key={id}>
        <CompanionLink id={id} game={game} />
        <span>{installed.has(id) ? 'Installed' : 'Not installed'}</span>
      </li>)}
    </ul> : error ? <p role="status">Status unavailable.{' '}
      <button className="text-button" type="button" onClick={onRetry}>Retry</button>
    </p> : <p role="status">Checking installed mods…</p>}
  </section>
}

export function WoodCompanions({ game, installed, hasGaps }: {
  game: Game
  installed: ReadonlySet<string>
  hasGaps: boolean
}) {
  return <>
    {installed.has('everycomp') && <p className="companion-note">
      Every Compat is installed. Counts include its generated furniture variants.
    </p>}
    {hasGaps && <p className="companion-note">
      Add textured variants like Mahogany Chairs with <CompanionLink id="everycomp" game={game} />,
      or use your own wood textures on <CompanionLink id="framedblocks" game={game} /> shapes.
    </p>}
  </>
}
