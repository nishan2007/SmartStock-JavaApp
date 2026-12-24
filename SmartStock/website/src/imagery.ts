import stationery from './imagery/stationery.jpg';
import crafts from './imagery/crafts.jpg';
import school from './imagery/school.jpg';
import office from './imagery/office.jpg';
import shirts from './imagery/shirts.jpg';
import embroidery from './imagery/embroidery.jpg';
import laser from './imagery/laser.jpg';
import sublimation from './imagery/sublimation.jpg';

export const departmentImages:Record<string,string>={stationery,'arts-crafts':crafts,school,office};
export const featuredServices=[
  {topic:'Custom T-Shirts',label:'T-Shirt Printing',image:shirts,description:'Print a design for your class, team or event.'},
  {topic:'Embroidery',label:'Embroidery',image:embroidery,description:'We embroider shirts, bags, towels and loose cloth. Have another idea? We’d love to see it.'},
  {topic:'Laser Engraving',label:'Laser Engraving',image:laser,description:'Choose from our range or show us your own piece. A photo or sketch is enough to start.'},
  {topic:'Sublimation',label:'Sublimation',image:sublimation,description:'Put full-colour photos and designs on mugs and gifts.'}
];

export function serviceLabel(topic:string) {
  if(topic==='Stationery')return 'Custom Stationery';
  return featuredServices.find(item=>item.topic===topic)?.label||topic;
}
