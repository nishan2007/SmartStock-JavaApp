export type ProjectKind='store'|'customer'|'other';
export type ProjectOption={
  kind:ProjectKind;
  label:string;
  hint:string;
  title:string;
  preparation:string;
  checklist:string[];
  request:string;
  example:string;
};
export type ServiceGuide={
  question:string;
  options:ProjectOption[];
};

const embroidery:ServiceGuide={
  question:'What would you like us to embroider?',
  options:[
    {
      kind:'store',label:'Our shirts',hint:'Choose a style and colour',
      title:'From artwork to stitches',
      preparation:'Choose a style or tell us the look you want. We’ll size your design for the shirt, turn it into a stitch pattern and match thread colours before stitching.',
      checklist:['Shirt style, colour and quantity in each size','Name or logo, thread colours and placement','Approximate design size and date needed'],
      request:'embroidery on shirts supplied by Deckers',
      example:'We need 10 navy polos, 6 medium and 4 large, with our logo on the left chest by 15 June.'
    },
    {
      kind:'customer',label:'Your own shirts',hint:'Bring your shirts or uniforms',
      title:'Bring your own shirts',
      preparation:'Show us a shirt and its fabric label first. We’ll check the stretch, seams and pockets, then choose a backing to keep the fabric steady while we stitch. Bring clean, dry shirts once we confirm the fit.',
      checklist:['A photo of the shirt and its fabric label','Artwork, thread colours, design size and placement','Shirt sizes, quantities and date needed'],
      request:'embroidery on shirts I’ll supply',
      example:'I have 8 cotton uniforms. Could you stitch each person’s name in blue above the pocket?'
    },
    {
      kind:'other',label:'Bags & more',hint:'Towels, aprons or loose cloth',
      title:'Have something else in mind?',
      preparation:'A monogram on a towel? A flower on a tote? Show us both sides of the item or cloth. We’ll check the lining, seams and space for the embroidery hoop, then suggest where the design will sit best.',
      checklist:['Photos of both sides and the type of fabric, if known','A sketch, name or logo and where it should go','Space for stitching, quantity and date needed'],
      request:'embroidery on fabric or another item',
      example:'Could you stitch a flower on a canvas bag? The front panel is about 20 cm wide and has a zip.'
    }
  ]
};

const engraving:ServiceGuide={
  question:'What would you like us to engrave?',
  options:[
    {
      kind:'store',label:'Our items',hint:'Browse pieces to engrave',
      title:'A design that fits the piece',
      preparation:'Choose an item or tell us the occasion. We’ll fit your artwork to the engraving area, check that fine lines and lettering will show up, then align the piece for engraving.',
      checklist:['Item, size and quantity','Exact names, dates, wording or artwork','Preferred placement and date needed'],
      request:'laser engraving on an item supplied by Deckers',
      example:'We need 6 awards with our school crest and a different name on each one by 15 June.'
    },
    {
      kind:'customer',label:'Your own item',hint:'Check a gift or keepsake',
      title:'Can we engrave your item?',
      preparation:'Send a photo before bringing it in. We’ll check the material, coating and shape, then see how to hold the piece and align the design. If the surface isn’t suitable, we’ll talk through alternatives.',
      checklist:['Photos, dimensions and any material or finish details','Exact wording or artwork, size and placement','How many pieces and when you need them'],
      request:'laser engraving on an item I’ll supply',
      example:'I have a wooden keepsake box. Could you engrave initials on the lid? It measures 15 × 10 cm.'
    },
    {
      kind:'other',label:'Custom ideas',hint:'Start with a sketch or photo',
      title:'Let’s work it out together',
      preparation:'Thinking of a set of tags, a personalised sign or something we haven’t listed? Start with a rough idea. We’ll suggest a material and shape, then adapt the lettering and line work to suit the space.',
      checklist:['What you want to make and how it will be used','A sketch or description, rough size and preferred finish','Quantity, date needed and any budget you have in mind'],
      request:'a custom laser engraving project',
      example:'I’m planning a wedding and would like wooden place tags. Could you help with the shape and lettering?'
    }
  ]
};

export function guideFor(topic:string){
  if(topic==='Embroidery')return embroidery;
  if(topic==='Laser Engraving')return engraving;
}
