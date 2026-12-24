// Synthetic shirt data for the loopback rehearsal. No store pricing or uploads.
const areas={
  FRONT:{x:.3,y:.31,w:.4,h:.48,widthIn:10,heightIn:12},
  CHEST:{x:.57,y:.30,w:.13,h:.13,widthIn:3,heightIn:3},
  BACK:{x:.3,y:.31,w:.4,h:.48,widthIn:10,heightIn:12}
};
const guides=Object.fromEntries(Object.keys(areas).map(area=>[area,{
  SINGLE:{id:1,materialId:1,name:'Vinyl',material:'Vinyl',price:200},
  FULL:{id:area==='CHEST'?3:2,materialId:2,name:area==='CHEST'?'Logo':'Full sheet',material:'Transfer paper',price:area==='CHEST'?250:500}
}]));
const colors={Navy:'#21365f',White:'#f6f6f6',Teal:'#239a90'};
function shirt(id,name,price,style){
  const variants=Object.keys(colors).flatMap((color,i)=>['S','M','L','XL'].map((size,j)=>({
    id:id*100+i*10+j,name:name+' '+color+' '+size,size,color,price
  })));
  return {id,name,description:'Sample garment for the local designer preview.',variants,guides,config:{
    websiteEnabled:true,colors,vinylColors:['#ffffff','#ff5b00','#7022a8'],areas,
    frontMockup:'/shop/shirt-front.png',backMockup:'/shop/shirt-back.png',...style
  }};
}
export const shirts=[
  shirt(601,'Cotton T-shirt',2200,{shirtType:'TEE',neckline:'ROUND'}),
  shirt(602,'V-neck T-shirt',2500,{shirtType:'TEE',neckline:'V',frontMockup:'/shop/shirt-vneck-front.png'}),
  shirt(603,'Team polo',3200,{shirtType:'COLLARED',neckline:'COLLAR',fabric:'DRY_FIT',frontMockup:'/shop/shirt-collared-front.png',backMockup:'/shop/shirt-collared-back.png'})
];
export function previewEstimate(design){
  const item=shirts.find(shirt=>shirt.id===design.itemId);
  const charges=Object.entries(design.areas).filter(([,area])=>area?.layers?.length)
    .map(([area,options])=>({...guides[area][options.mode],area,mode:options.mode}));
  const printPrice=charges.reduce((total,charge)=>total+charge.price,0);
  const lines=design.groups.map(({variantId,quantity})=>{
    const variant=item.variants.find(option=>option.id===variantId);
    return {...variant,quantity,printPrice,total:(variant.price+printPrice)*quantity};
  });
  const subtotal=lines.reduce((sum,line)=>sum+line.total,0);
  return {fingerprint:'preview-only',itemId:item.id,itemName:item.name,
    quantity:lines.reduce((sum,line)=>sum+line.quantity,0),lines,charges,subtotal,vat:0,rounding:0,total:subtotal};
}
