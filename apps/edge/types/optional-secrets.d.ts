// Optional runtime secrets that are intentionally not listed in wrangler `secrets.required`
// so they can be deleted once initial bootstrapping is complete.
interface ApiEnv {
  BOOTSTRAP_SECRET?: string;
  CF_ACCOUNT_ID?: string;
  CF_AIG_TOKEN?: string;
  CF_QUEUE_ID?: string;
  CF_QUEUE_API_TOKEN?: string;
  CF_ANALYTICS_API_TOKEN?: string;
}

declare namespace Cloudflare {
  interface Env {
    BOOTSTRAP_SECRET?: string;
    CF_ACCOUNT_ID?: string;
    CF_AIG_TOKEN?: string;
    CF_QUEUE_ID?: string;
    CF_QUEUE_API_TOKEN?: string;
    CF_ANALYTICS_API_TOKEN?: string;
  }
}
