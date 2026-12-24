import {WorkerEntrypoint} from 'cloudflare:workers';
import {listStorefrontOrigins} from './index.mjs';

export {default, StoreNetwork} from './index.mjs';

export class StorefrontDirectory extends WorkerEntrypoint {
  listStorefrontOrigins(requestedIds){
    return listStorefrontOrigins(this.env,requestedIds);
  }
}
