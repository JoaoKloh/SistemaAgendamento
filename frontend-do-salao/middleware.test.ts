// @vitest-environment node
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { NextRequest } from "next/server"
import { middleware } from "./middleware"

// O middleware só decodifica o JWT (sem verificar assinatura), então um
// token sem assinatura real basta para os cenários.
function jwt(payload: Record<string, unknown>) {
  const b64 = (obj: unknown) => Buffer.from(JSON.stringify(obj)).toString("base64url")
  return `${b64({ alg: "RS256" })}.${b64(payload)}.assinatura`
}

const agora = () => Math.floor(Date.now() / 1000)
const tokenUsuario = (exp: number) => jwt({ sub: "cliente@teste.com", roles: ["ROLE_USER"], exp })
const tokenAdmin = (exp: number) => jwt({ sub: "admin@teste.com", roles: ["ROLE_ADMIN"], exp })

function requisicao(caminho: string, cookies: Record<string, string>) {
  const cookie = Object.entries(cookies).map(([k, v]) => `${k}=${v}`).join("; ")
  return new NextRequest(`http://localhost:3000${caminho}`, {
    headers: { cookie, "x-forwarded-for": "203.0.113.7" },
  })
}

function respostaRefresh(status: number, accessToken?: string) {
  const headers = new Headers()
  if (accessToken) {
    headers.append("set-cookie", `accessToken=${accessToken}; Path=/; Max-Age=3600; Secure; HttpOnly; SameSite=None`)
    headers.append("set-cookie", "is-authenticated=true; Path=/; Max-Age=3600; Secure; SameSite=None")
  }
  return new Response(null, { status, headers })
}

let fetchMock: ReturnType<typeof vi.fn>

beforeEach(() => {
  fetchMock = vi.fn()
  vi.stubGlobal("fetch", fetchMock)
})

afterEach(() => {
  vi.unstubAllGlobals()
})

function cookiesApagados(res: Response) {
  return res.headers
    .getSetCookie()
    .filter((c) => /Max-Age=0|Expires=Thu, 01 Jan 1970/i.test(c))
    .map((c) => c.split("=")[0])
}

describe("middleware — renovação de sessão", () => {
  it("access token expirado + refresh válido: renova e segue para a página com o novo token", async () => {
    const novo = tokenUsuario(agora() + 3600)
    fetchMock.mockResolvedValue(respostaRefresh(204, novo))

    const res = await middleware(
      requisicao("/meus-agendamentos", { accessToken: tokenUsuario(agora() - 60), refreshToken: "r" }),
    )

    expect(res.headers.get("location")).toBeNull()
    const [url, init] = fetchMock.mock.calls[0]
    expect(url).toMatch(/\/login\/refreshToken$/)
    expect(init.method).toBe("POST")
    expect(new Headers(init.headers).get("cookie")).toContain("refreshToken=r")
    expect(new Headers(init.headers).get("x-forwarded-for")).toBe("203.0.113.7")

    // Set-Cookie do backend repassado sem alterar atributos.
    const setCookies = res.headers.getSetCookie()
    expect(setCookies).toContain(`accessToken=${novo}; Path=/; Max-Age=3600; Secure; HttpOnly; SameSite=None`)
    expect(setCookies.some((c) => c.startsWith("is-authenticated=true"))).toBe(true)
    // E o SSR desta mesma requisição já recebe o novo access token.
    expect(res.headers.get("x-middleware-request-cookie")).toContain(`accessToken=${novo}`)
  })

  it("sem access token mas com refresh válido: admin continua no painel", async () => {
    fetchMock.mockResolvedValue(respostaRefresh(204, tokenAdmin(agora() + 3600)))

    const res = await middleware(requisicao("/admin/agendamentos", { refreshToken: "r" }))

    expect(res.headers.get("location")).toBeNull()
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it("refresh expirado/inválido (401): vai ao login com ?redirect= e apaga os cookies", async () => {
    fetchMock.mockResolvedValue(respostaRefresh(401))

    const res = await middleware(requisicao("/agendamento?data=2030-01-10", { refreshToken: "r" }))

    expect(new URL(res.headers.get("location")!).pathname + new URL(res.headers.get("location")!).search).toBe(
      "/auth/login?redirect=%2Fagendamento%3Fdata%3D2030-01-10",
    )
    expect(cookiesApagados(res)).toEqual(expect.arrayContaining(["accessToken", "refreshToken", "is-authenticated"]))
  })

  it("falha transitória do backend não apaga o refresh token", async () => {
    fetchMock.mockResolvedValue(respostaRefresh(500))

    const res = await middleware(requisicao("/agendamento", { refreshToken: "r" }))

    expect(res.headers.get("location")).toContain("/auth/login")
    expect(cookiesApagados(res)).not.toContain("refreshToken")
  })

  it("erro de rede ao renovar mantém o comportamento original", async () => {
    fetchMock.mockRejectedValue(new TypeError("fetch failed"))

    const res = await middleware(requisicao("/agendamento", { refreshToken: "r" }))

    expect(res.headers.get("location")).toContain("/auth/login")
  })

  it("access token válido não chama o refresh", async () => {
    const res = await middleware(
      requisicao("/meus-agendamentos", { accessToken: tokenUsuario(agora() + 600), refreshToken: "r" }),
    )

    expect(fetchMock).not.toHaveBeenCalled()
    expect(res.headers.get("location")).toBeNull()
  })

  it("sem refresh token não chama o backend", async () => {
    const res = await middleware(requisicao("/agendamento", {}))

    expect(fetchMock).not.toHaveBeenCalled()
    expect(res.headers.get("location")).toContain("/auth/login?redirect=%2Fagendamento")
  })

  it("usuário comum autenticado em rota admin: redireciona para a home sem renovar nem deslogar", async () => {
    const res = await middleware(
      requisicao("/admin", { accessToken: tokenUsuario(agora() + 600), refreshToken: "r" }),
    )

    expect(fetchMock).not.toHaveBeenCalled()
    expect(new URL(res.headers.get("location")!).pathname).toBe("/")
    expect(cookiesApagados(res)).toEqual([])
  })

  it("usuário comum renovado em rota admin: recebe o novo cookie e vai para a home", async () => {
    fetchMock.mockResolvedValue(respostaRefresh(204, tokenUsuario(agora() + 3600)))

    const res = await middleware(requisicao("/admin", { refreshToken: "r" }))

    expect(new URL(res.headers.get("location")!).pathname).toBe("/")
    expect(res.headers.getSetCookie().some((c) => c.startsWith("accessToken="))).toBe(true)
    expect(cookiesApagados(res)).toEqual([])
  })

  it("/auth/login com refresh válido renova e devolve ao destino pedido", async () => {
    fetchMock.mockResolvedValue(respostaRefresh(204, tokenUsuario(agora() + 3600)))

    const res = await middleware(requisicao("/auth/login?redirect=%2Fmeus-agendamentos", { refreshToken: "r" }))

    expect(new URL(res.headers.get("location")!).pathname).toBe("/meus-agendamentos")
    expect(res.headers.getSetCookie().some((c) => c.startsWith("accessToken="))).toBe(true)
  })
})
