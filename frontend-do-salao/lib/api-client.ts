import { exigeAutenticacao, montarUrlLogin } from "@/lib/auth-redirect"

export const REFRESH_PATH = "/api/login/refreshToken"

// Um 401 nas rotas de login é resposta às credenciais (OTP), não sessão
// expirada; a própria renovação também nunca dispara outra renovação.
const PREFIXOS_SEM_RENOVACAO = ["/api/login/"]

type ResultadoRenovacao = "renovado" | "sessao-expirada" | "falha"

// Indireção apenas para os testes observarem o redirecionamento
// (window.location não pode ser substituído no jsdom).
export const navegacao = {
  irPara: (url: string) => window.location.assign(url),
}

// Promessa compartilhada: vários 401 simultâneos aguardam a mesma renovação
// em vez de cada um disparar a sua.
let renovacaoEmAndamento: Promise<ResultadoRenovacao> | null = null
let redirecionandoParaLogin = false

async function executarRenovacao(): Promise<ResultadoRenovacao> {
  try {
    const res = await fetch(REFRESH_PATH, { method: "POST", credentials: "include" })
    // 409: o backend já vê um access token válido (outra aba ou requisição
    // renovou antes), então basta repetir a chamada original.
    if (res.ok || res.status === 409) return "renovado"
    if (res.status === 401) return "sessao-expirada"
    // 429/5xx não provam que a sessão acabou: devolve o 401 original sem deslogar.
    return "falha"
  } catch {
    return "falha"
  }
}

export function renovarSessao(): Promise<ResultadoRenovacao> {
  if (!renovacaoEmAndamento) {
    renovacaoEmAndamento = executarRenovacao().finally(() => {
      renovacaoEmAndamento = null
    })
  }
  return renovacaoEmAndamento
}

function rotaAtualExigeLogin(pathname: string): boolean {
  return exigeAutenticacao(pathname) || pathname === "/admin" || pathname.startsWith("/admin/")
}

// Os cookies HttpOnly (accessToken/refreshToken) só podem ser limpos pelo
// servidor — o middleware faz isso ao confirmar a sessão expirada. Aqui só
// some o cookie auxiliar da interface e, em página protegida, vai ao login
// levando o destino em ?redirect=.
function tratarSessaoExpirada() {
  if (typeof window === "undefined") return
  document.cookie = "is-authenticated=; Max-Age=0; Path=/; Secure; SameSite=None"

  const { pathname, search } = window.location
  if (!redirecionandoParaLogin && rotaAtualExigeLogin(pathname)) {
    redirecionandoParaLogin = true
    navegacao.irPara(montarUrlLogin(pathname + search))
  }
}

function podeRenovar(url: string): boolean {
  const caminho = url.startsWith("http") ? new URL(url).pathname : url
  return caminho !== REFRESH_PATH && !PREFIXOS_SEM_RENOVACAO.some((prefixo) => caminho.startsWith(prefixo))
}

/**
 * fetch do navegador para o BFF (/api/*) com renovação automática da sessão.
 *
 * Só um 401 aciona a renovação; 403 (sem permissão), erros de rede e demais
 * status são devolvidos intactos ao chamador. A requisição original é
 * repetida no máximo uma vez, e a resposta dessa repetição é devolvida como
 * vier, sem nova renovação.
 */
export async function apiFetch(url: string, init: RequestInit = {}): Promise<Response> {
  const config: RequestInit = { ...init, credentials: init.credentials ?? "include" }
  const res = await fetch(url, config)

  if (res.status !== 401 || !podeRenovar(url)) return res

  const resultado = await renovarSessao()
  if (resultado === "renovado") return fetch(url, config)
  if (resultado === "sessao-expirada") tratarSessaoExpirada()
  return res
}

// Uso exclusivo dos testes: zera o estado do módulo entre cenários.
export function __resetApiClientParaTestes() {
  renovacaoEmAndamento = null
  redirecionandoParaLogin = false
}
