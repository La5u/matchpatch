import { useState } from 'react'
import ItemIcon from './ItemIcon'
import { displayName, isPositiveInteger, isResourceId } from './Triage'
import type { PatchPlan } from './types'

type Conversion = PatchPlan['customConversions'][number]

export default function Conversions({ conversions, onChange, demo, showTechnical }: {
  conversions: Conversion[]
  onChange: (conversions: Conversion[]) => void
  demo: boolean
  showTechnical: boolean
}) {
  const [input, setInput] = useState('')
  const [output, setOutput] = useState('')
  const [count, setCount] = useState('4')
  const [editing, setEditing] = useState<string | null>(null)
  const [error, setError] = useState('')

  function reset() {
    setInput('')
    setOutput('')
    setCount('4')
    setEditing(null)
    setError('')
  }

  return <div className="conversion-section">
    <form className="table-card conversion-form" onSubmit={event => {
      event.preventDefault()
      const inputItem = input.trim()
      const outputItem = output.trim()
      if (!isResourceId(inputItem) || !isResourceId(outputItem) || !isPositiveInteger(count)) {
        setError('Use namespaced item IDs and a positive whole number for the output.')
        return
      }
      const outputCount = Number(count)
      if (conversions.some(conversion => conversion.id !== editing && conversion.inputItem === inputItem &&
          conversion.outputItem === outputItem && conversion.outputCount === outputCount)) {
        setError('This conversion is already in your plan.')
        return
      }
      const recipePath = `${inputItem.replace(/[:/]/g, '_')}_to_${outputItem.replace(/[:/]/g, '_')}`
      let id = editing ?? `matchpatch:${recipePath}`
      let suffix = 2
      while (!editing && conversions.some(conversion => conversion.id === id)) {
        id = `matchpatch:${recipePath}_${suffix++}`
      }
      const conversion = { id, inputItem, outputItem, outputCount }
      onChange(editing
        ? conversions.map(current => current.id === editing ? conversion : current)
        : [...conversions, conversion])
      reset()
    }}>
      <div className="conversion-title">
        <h3>{editing ? 'Edit conversion' : 'New conversion'}</h3>
        {demo && !editing && <button className="text-button" type="button" onClick={() => {
          setInput('aquaculture:muskellunge')
          setOutput('farmersdelight:cod_slice')
          setCount('4')
          setError('')
        }}>Use sample conversion</button>}
      </div>
      <div className="conversion-fields">
        <label>Input item
          <span className="item-input">{isResourceId(input.trim()) && <ItemIcon id={input.trim()} />}<span>1×</span><input type="text" value={input} spellCheck={false} required
            placeholder="aquaculture:muskellunge" onChange={event => setInput(event.target.value)} /></span>
        </label>
        <span className="conversion-arrow" aria-hidden="true">→</span>
        <label>Output item
          <span className="item-input">{isResourceId(output.trim()) && <ItemIcon id={output.trim()} />}
            <input type="text" value={output} spellCheck={false} required placeholder="farmersdelight:cod_slice"
              onChange={event => setOutput(event.target.value)} />
          </span>
        </label>
        <label>Makes
          <input className="count-input" type="number" value={count} min="1" max="2147483647" step="1" required
            onChange={event => setCount(event.target.value)} />
        </label>
      </div>
      {error && <p className="error-text" role="alert">{error}</p>}
      <div className="conversion-actions">
        <button className="button primary" type="submit">{editing ? 'Save conversion' : '+ Add conversion'}</button>
        {editing && <button className="button" type="button" onClick={reset}>Cancel</button>}
      </div>
    </form>
    {conversions.length > 0 && <div className="table-card">
      <div className="table-scroll">
        <table className="conversion-table">
          <thead><tr><th scope="col">Input</th><th scope="col">Output</th><th scope="col">Actions</th></tr></thead>
          <tbody>{conversions.map(conversion => <tr key={conversion.id}>
            <td><span className="item-name"><ItemIcon id={conversion.inputItem} count={1} />
              {showTechnical ? <code>{conversion.inputItem}</code> : displayName(conversion.inputItem)}</span></td>
            <td><span className="item-name"><ItemIcon id={conversion.outputItem} count={conversion.outputCount} />
              {showTechnical ? <code>{conversion.outputItem}</code> : displayName(conversion.outputItem)}</span></td>
            <td><div className="inline-actions">
              <button className="text-button" type="button" onClick={() => {
                setEditing(conversion.id)
                setInput(conversion.inputItem)
                setOutput(conversion.outputItem)
                setCount(String(conversion.outputCount))
                setError('')
              }}>Edit</button>
              <button className="text-button remove" type="button" onClick={() => {
                onChange(conversions.filter(current => current.id !== conversion.id))
                if (editing === conversion.id) reset()
              }}>Remove</button>
            </div></td>
          </tr>)}</tbody>
        </table>
      </div>
    </div>}
  </div>
}
