import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { __resetApiClientParaTestes } from "@/lib/api-client"
import {
  ehDataISOValida,
  formatarDataPorExtenso,
  MENSAGEM_ERRO_GENERICO,
  MENSAGEM_JA_SUSPENSA,
  solicitarSuspensaoData,
} from "./suspender-data"

function json(status: number, corpo: unknown) {
  return new Response(JSON.stringify(corpo), { status, headers: { "Content-Type": "application/json" } })
}

let fetchMock: ReturnType<typeof vi.fn>

beforeEach(() => {
  __resetApiClientParaTestes()
  fetchMock = vi.fn()
  vi.stubGlobal("fetch", fetchMock)
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe("solicitarSuspensaoData", () => {
  it("envia POST ao BFF com o contrato { data } no formato YYYY-MM-DD", async () => {
    fetchMock.mockResolvedValue(json(201, { dataSuspensa: "2026-12-20", agendamentosCancelados: 3 }))

    const resultado = await solicitarSuspensaoData("2026-12-20")

    expect(fetchMock).toHaveBeenCalledTimes(1)
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit]
    expect(url).toBe("/api/admin/datas-suspensas")
    expect(init.method).toBe("POST")
    expect(init.credentials).toBe("include")
    expect(JSON.parse(init.body as string)).toEqual({ data: "2026-12-20" })
    expect(resultado).toEqual({
      status: "sucesso",
      resposta: { dataSuspensa: "2026-12-20", agendamentosCancelados: 3 },
    })
  })

  it("trata 409 como data já suspensa, não como erro inesperado", async () => {
    fetchMock.mockResolvedValue(json(409, { status: "CONFLICT", message: "Esta data já está suspensa." }))

    expect(await solicitarSuspensaoData("2026-12-20")).toEqual({
      status: "ja-suspensa",
      mensagem: MENSAGEM_JA_SUSPENSA,
    })
  })

  it("repassa a mensagem de validação do backend em 400", async () => {
    fetchMock.mockResolvedValue(json(400, { message: "Não é possível suspender uma data que já passou" }))

    expect(await solicitarSuspensaoData("2020-01-01")).toEqual({
      status: "erro",
      mensagem: "Não é possível suspender uma data que já passou",
    })
  })

  it("não expõe detalhes técnicos em 5xx", async () => {
    fetchMock.mockResolvedValue(json(500, { message: "NullPointerException at AgendamentoService:431" }))

    expect(await solicitarSuspensaoData("2026-12-20")).toEqual({ status: "erro", mensagem: MENSAGEM_ERRO_GENERICO })
  })

  it("devolve erro amigável quando o backend está indisponível (falha de rede)", async () => {
    fetchMock.mockRejectedValue(new TypeError("fetch failed"))

    expect(await solicitarSuspensaoData("2026-12-20")).toEqual({ status: "erro", mensagem: MENSAGEM_ERRO_GENERICO })
  })

  it("informa falta de permissão em 403 sem tentar renovar a sessão", async () => {
    fetchMock.mockResolvedValue(json(403, { message: "Você não tem permissão para acessar este recurso." }))

    const resultado = await solicitarSuspensaoData("2026-12-20")

    expect(resultado.status).toBe("erro")
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })

  it("em 401 delega a renovação ao apiFetch e repete a chamada", async () => {
    fetchMock
      .mockResolvedValueOnce(json(401, {}))
      .mockResolvedValueOnce(new Response(null, { status: 200 })) // refreshToken
      .mockResolvedValueOnce(json(201, { dataSuspensa: "2026-12-20", agendamentosCancelados: 0 }))

    const resultado = await solicitarSuspensaoData("2026-12-20")

    expect(resultado.status).toBe("sucesso")
    expect(fetchMock.mock.calls.map(([u]) => u)).toEqual([
      "/api/admin/datas-suspensas",
      "/api/login/refreshToken",
      "/api/admin/datas-suspensas",
    ])
  })
})

describe("ehDataISOValida", () => {
  it.each(["2026-12-20", "2028-02-29"])("aceita %s", (valor) => {
    expect(ehDataISOValida(valor)).toBe(true)
  })

  it.each(["", "20/12/2026", "2026-13-01", "2026-02-30", "2026-12-20T00:00:00Z"])("rejeita %s", (valor) => {
    expect(ehDataISOValida(valor)).toBe(false)
  })
})

describe("formatarDataPorExtenso", () => {
  it.each([
    ["2026-12-20", "20 de dezembro de 2026"],
    ["2027-01-01", "1 de janeiro de 2027"],
    ["2026-12-31", "31 de dezembro de 2026"],
  ])("exibe %s exatamente no dia escolhido, sem deslocamento de fuso", (iso, esperado) => {
    expect(formatarDataPorExtenso(iso)).toContain(esperado)
  })
})
