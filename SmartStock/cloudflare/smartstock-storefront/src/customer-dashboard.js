const routes=new Set(['account','auth/session','auth/activate','auth/verify','auth/recover','auth/reset',
  'auth/login','auth/logout','auth/password','auth/profile','auth/profile-confirm','upload-pass','upload-receipts']);

export function accountPath(path){
  return path.startsWith('/shop/api/v1/')&&routes.has(path.slice('/shop/api/v1/'.length));
}

// Each server independently validates the cookie, revocation state and the verified customer UUID.
// Only return local data. No private snapshots or cross-customer cache at the gateway.
export async function dashboard(stores,selected,read,json,beforeReceipt){
  const results=await Promise.all(stores.map(async origin=>{
    try{
      const response=await read(origin,JSON.stringify({storeId:origin.storeId,_dashboard:true,beforeReceipt}));
      if(!response.ok)return {status:response.status};
      const data=await response.json();
      if(data.stores?.length!==1||data.stores[0].locationId!==origin.storeId||data.dashboardVersion!==1)return {};
      return {data};
    }catch{return {};}
  }));
  if(results.some(r=>r.status===401||r.status===403))return json({message:'Sign in again to see your account.'},401);
  const available=results.map(r=>r.data).filter(Boolean);
  if(!available.length)return json({message:'Account details are temporarily unavailable. Please try again.'},503);
  const current=available.find(a=>a.stores[0].locationId===selected);
  const result={...(current||available[0]),favorites:current?.favorites||[]};
  result.unavailableStores=stores.filter((_,i)=>!results[i].data).map(s=>s.storeId);
  for(const field of ['stores','receipts','orders','quoteRequests','designApprovals','designApprovalHistory'])
    result[field]=available.flatMap(a=>a[field]||[]);
  result.receipts.sort((a,b)=>Date.parse(b.date)-Date.parse(a.date));
  result.orders.sort((a,b)=>Date.parse(b.created_at)-Date.parse(a.created_at));
  const rewards=available.map(a=>a.rewards).filter(Boolean);
  result.rewards=rewards.find(r=>!r.unavailable)||rewards[0];
  return json(result);
}
