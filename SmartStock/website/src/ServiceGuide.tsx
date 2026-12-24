import {useId,useState} from 'react';
import {ArrowDown,Check,ChevronDown} from 'lucide-react';
import optionsImage from './imagery/service-options.jpg';
import type {ProjectKind,ProjectOption,ServiceGuide} from './serviceGuides';

type Props={
  guide:ServiceGuide;
  option:ProjectOption;
  onChoose:(kind:ProjectKind)=>void;
  onPricing:()=>void;
  hasCatalogue:boolean;
};

export function ServiceOptions({guide,option,onChoose,onPricing,hasCatalogue}:Props){
  const details=useId();
  const title=useId();
  const [expanded,setExpanded]=useState(false);
  const catalogue=option.kind==='store'&&hasCatalogue;
  const visible=!catalogue||expanded;
  return <section className="service-options" aria-label={guide.question}>
    <div className="project-choices" role="group" aria-label={guide.question}>
      {guide.options.map(choice=><button type="button" key={choice.kind} aria-pressed={choice===option}
        aria-label={choice.label} aria-description={choice.hint} aria-controls={details}
        onClick={()=>{setExpanded(true);onChoose(choice.kind);}}>
        <span className="choice-image"><img src={optionsImage} width={1536} height={1024} alt=""/></span>
        <span className="choice-label"><strong>{choice.label}</strong><span>{choice.hint}</span></span>
        <span className="choice-indicator" aria-hidden="true">{option===choice&&<Check size={15} strokeWidth={3}/>}</span>
      </button>)}
    </div>
    <div className="project-brief" data-catalogue={catalogue}>
      {catalogue&&<button type="button" className="guide-toggle" aria-expanded={expanded} aria-controls={details}
        onClick={()=>setExpanded(!expanded)}>
        <ChevronDown size={19} aria-hidden="true"/>How it works<span> &amp; what to send</span>
      </button>}
      <section id={details} aria-labelledby={title} className="project-instructions" hidden={!visible} aria-live="polite" aria-atomic="true">
        <div>
          <h2 id={title}>{option.title}</h2>
          <p>{option.preparation}</p>
          {option.kind==='store'&&!hasCatalogue&&<p>Contact us for the current selection at your store.</p>}
        </div>
        <div>
          <h3>What to share</h3>
          <ul>{option.checklist.map(item=><li key={item}><Check size={17} aria-hidden="true"/>{item}</li>)}</ul>
        </div>
      </section>
      <button type="button" className="button-solid" onClick={onPricing}>Ask about pricing <ArrowDown size={17}/></button>
    </div>
  </section>;
}
