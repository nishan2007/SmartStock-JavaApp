import type {CustomServiceItem} from './ServiceItemDetail';
type Catalog<T>={
  unavailableServices?:string[];shirts?:unknown[];sublimationProducts?:T[];businessCardsProducts?:T[];
  largeFormatPrintingProducts?:T[];laserProducts?:T[];customItemCategories?:{name:string;items:T[]}[]
};
export function serviceDirectory<T extends CustomServiceItem>(catalog?:Catalog<T>|null):{
  groups:{topic:string;title:string;items:T[]}[];topics:string[];directory:{topic:string;count:number}[]
};
