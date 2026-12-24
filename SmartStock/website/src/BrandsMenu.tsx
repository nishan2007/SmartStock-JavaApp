import {useEffect, useId, useRef, useState} from 'react';
import {ArrowRight, ChevronDown, Search} from 'lucide-react';
import {brandShopUrl} from './routes.mjs';

export function brandKey(name?: string) {
  return (name || '').trim().toLowerCase();
}

export function catalogueBrands(products: {brand?: string}[]) {
  const names = new Map<string, string>();
  for (const product of products) {
    const key = brandKey(product.brand);
    if (key && !names.has(key)) names.set(key, product.brand!.trim());
  }
  return [...names.values()].sort((a, b) => a.localeCompare(b, 'en', {sensitivity: 'base', numeric: true}));
}

function searchKey(value: string) {
  return value.toLowerCase().normalize('NFD').replace(/\p{M}/gu, '').replace(/[^\p{L}\p{N}]/gu, '');
}

type Props = {
  brands: string[];
  selected: string;
  loading: boolean;
  mobile?: boolean;
  panelState?: {open:boolean; setOpen:(value:boolean)=>void};
  onSelect: (brand: string) => void;
};

export function BrandsMenu({brands, selected, loading, mobile = false, onSelect, panelState}: Props) {
  const [mobileOpen, setMobileOpen] = useState(false);
  const {open,setOpen}=panelState||{open:mobileOpen,setOpen:setMobileOpen};
  const [query, setQuery] = useState('');
  const panelId = useId();
  const wrapper = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const search = useRef<HTMLInputElement>(null);
  const panel = useRef<HTMLDivElement>(null);

  const close = () => {
    setOpen(false);
    setQuery('');
  };

  useEffect(() => {
    if (!open) {setQuery('');return;}
    if (!mobile) return;
    const dismiss = (event: PointerEvent) => {
      if (!wrapper.current?.contains(event.target as Node)) {
        setMobileOpen(false);
        setQuery('');
      }
    };
    document.addEventListener('pointerdown', dismiss);
    return () => document.removeEventListener('pointerdown', dismiss);
  }, [open,mobile]);

  const groups = new Map<string, string[]>();
  const needle = searchKey(query);
  for (const name of open ? brands : []) {
    if (needle && !searchKey(name).includes(needle)) continue;
    const initial = searchKey(name)[0]?.toUpperCase();
    const letter = initial && /\p{L}/u.test(initial) ? initial : '#';
    const group = groups.get(letter) || [];
    group.push(name);
    groups.set(letter, group);
  }

  return <div
    className={mobile ? 'brands-menu mobile-brands' : 'brands-menu desktop-brands'}
    ref={wrapper}
    onPointerEnter={event => {
      if (!mobile && event.pointerType === 'mouse') setOpen(true);
    }}
    onPointerLeave={event => {
      if (!mobile && event.pointerType === 'mouse' && !panel.current?.contains(document.activeElement)) close();
    }}
    onBlur={event => {
      if (!event.currentTarget.contains(event.relatedTarget as Node)) close();
    }}
    onKeyDown={event => {
      if (open && event.key === 'Escape') {
        event.preventDefault();
        close();
        trigger.current?.focus();
      }
    }}
  >
    <button className="brands-trigger" ref={trigger} aria-expanded={open} aria-controls={open?panelId:undefined}
      onClick={() => {
        if (mobile && open) close();
        else {
          setOpen(true);
          if (!mobile) requestAnimationFrame(() => search.current?.focus({preventScroll: true}));
        }
      }}>
      Brands <ChevronDown size={14} aria-hidden="true"/>
    </button>
    {open && <div className="brands-panel" id={panelId} ref={panel}>
      <label className="brands-search">
        <Search size={17} aria-hidden="true"/>
        <input ref={search} value={query} onChange={event => setQuery(event.target.value)}
          type="search" aria-label="Find a brand" placeholder="Find a brand"/>
      </label>
      <div className="brands-scroll">
        {groups.size ? <div className="brands-columns">
          {[...groups].map(([letter, names]) => <div className="brands-group" key={letter}>
            <h2>{letter}</h2>
            <ul>
              {names.map(name => <li key={name}>
                <a href={brandShopUrl(name)} aria-current={brandKey(selected) === brandKey(name) ? 'page' : undefined}
                  onClick={event => {
                    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
                    event.preventDefault();
                    close();
                    onSelect(name);
                  }}>
                  {name}<ArrowRight size={14} aria-hidden="true"/>
                </a>
              </li>)}
            </ul>
          </div>)}
        </div> : <p role="status">{loading ? 'Loading brands…' : brands.length ? 'No matching brands.' : 'No brands available for this store.'}</p>}
      </div>
    </div>}
  </div>;
}
