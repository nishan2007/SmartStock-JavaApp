export function employeeOriginHost(env){
  const store=env.MANAGED_EMPLOYEE_STORE_ID;
  if(store===undefined||store==='')return env.EMPLOYEE_TUNNEL_HOST;
  if(!/^[1-9][0-9]{0,8}$/.test(String(store)))throw new Error('Invalid managed employee store ID.');
  return `store-${store}-web.deckers.gy`;
}
