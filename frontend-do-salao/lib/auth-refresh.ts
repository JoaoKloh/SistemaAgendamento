export type ResultadoRenovacaoServidor =
  | { status: "renovado"; accessToken: string; setCookies: string[] }
  | { status: "sessao-expirada" | "falha" }

function lerValorCookie(setCookies: string[], nome: string): string | null {
  for (const cookie of setCookies) {
    const [par] = cookie.split(";")
    const separador = par.indexOf("=")
    if (separador > 0 && par.slice(0, separador).trim() === nome) {
      return par.slice(separador + 1).trim() || null
    }
  }
  return null
}

/**
 * Chama POST /login/refreshToken direto no Spring a partir do middleware,
 * repassando os cookies do navegador. Usado antes de renderizar páginas
 * protegidas (SSR) quando o access token já expirou mas o refresh token
 * ainda existe — sem isso, a sessão cairia a cada hora mesmo com o refresh
 * token válido.
 *
 * Os Set-Cookie do backend são devolvidos como vieram para o middleware
 * repassá-los ao navegador sem alterar atributos (HttpOnly, Secure, SameSite).
 */
export async function renovarSessaoNoServidor(
  backendUrl: string,
  cookieHeader: string,
  encaminhadoPara: string | null = null,
): Promise<ResultadoRenovacaoServidor> {
  const headers = new Headers({ cookie: cookieHeader })
  // Mantém o IP do cliente para o rate limit do backend, que agrupa por
  // X-Forwarded-For; sem isso todos os usuários dividiriam o mesmo balde.
  if (encaminhadoPara) headers.set("x-forwarded-for", encaminhadoPara)

  try {
    const res = await fetch(`${backendUrl}/login/refreshToken`, {
      method: "POST",
      headers,
      cache: "no-store",
      redirect: "manual",
    })

    if (res.ok) {
      const setCookies = res.headers.getSetCookie?.() ?? []
      const accessToken = lerValorCookie(setCookies, "accessToken")
      return accessToken ? { status: "renovado", accessToken, setCookies } : { status: "falha" }
    }
    // Só 401 significa refresh token inválido/expirado/revogado. Qualquer
    // outro status (409, 429, 5xx) não justifica apagar a sessão.
    return { status: res.status === 401 ? "sessao-expirada" : "falha" }
  } catch {
    return { status: "falha" }
  }
}
