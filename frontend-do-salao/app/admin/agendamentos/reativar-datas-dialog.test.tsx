import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { SWRConfig } from "swr"
import { toast } from "sonner"
import { __resetApiClientParaTestes } from "@/lib/api-client"
import { MENSAGEM_LISTA_VAZIA, ReativarDatasDialog } from "./reativar-datas-dialog"

vi.mock("sonner", () => ({
  toast: { success: vi.fn(), warning: vi.fn(), error: vi.fn() },
}))

const HOJE = "2026-12-08"
const URL_LISTA = "/api/admin/datas-suspensas"

let suspensas: string[]
let statusDelete: Record<string, number>
let falharListagem: boolean
let fetchMock: ReturnType<typeof vi.fn>

function json(status: number, corpo: unknown) {
  return new Response(JSON.stringify(corpo), { status, headers: { "Content-Type": "application/json" } })
}

// Backend simulado: o DELETE remove a data da lista, como o Spring faria.
function configurarFetch() {
  fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
    if (url === URL_LISTA && (!init?.method || init.method === "GET")) {
      if (falharListagem) return json(500, { message: "stacktrace" })
      return json(200, suspensas.map((dataSuspensa) => ({ dataSuspensa })))
    }
    if (url.startsWith(`${URL_LISTA}/`) && init?.method === "DELETE") {
      const data = url.slice(URL_LISTA.length + 1)
      const status = statusDelete[data] ?? 204
      if (status === 204) suspensas = suspensas.filter((d) => d !== data)
      return new Response(null, { status })
    }
    throw new Error(`rota não simulada: ${init?.method ?? "GET"} ${url}`)
  })
  vi.stubGlobal("fetch", fetchMock)
}

const chamadasDelete = () => fetchMock.mock.calls.filter(([, init]) => (init as RequestInit | undefined)?.method === "DELETE")
const chamadasLista = () => fetchMock.mock.calls.filter(([url, init]) => url === URL_LISTA && !(init as RequestInit | undefined)?.method)

function renderizar() {
  const onFechar = vi.fn()
  render(
    <SWRConfig value={{ provider: () => new Map(), dedupingInterval: 0 }}>
      <ReativarDatasDialog dataMinima={HOJE} onFechar={onFechar} />
    </SWRConfig>
  )
  return { onFechar }
}

const lista = () => screen.getByTestId("lista-datas-suspensas")
const caixa = (texto: RegExp) => within(lista()).getByRole("checkbox", { name: texto })
const botaoSalvar = () => screen.getByRole("button", { name: /Salvar|Salvando/ })

beforeEach(() => {
  vi.clearAllMocks()
  __resetApiClientParaTestes()
  suspensas = ["2026-12-07", "2026-12-08", "2026-12-20", "2027-01-15"]
  statusDelete = {}
  falharListagem = false
  configurarFetch()
})

afterEach(() => {
  vi.unstubAllGlobals()
})

describe("ReativarDatasDialog", () => {
  it("ao abrir consulta o GET pelo BFF e lista hoje e datas futuras, sem datas passadas", async () => {
    renderizar()

    expect(screen.getByRole("heading", { name: "Reativar datas suspensas" })).toBeInTheDocument()
    expect(await screen.findByText(/8 de dezembro de 2026/)).toBeInTheDocument()
    expect(screen.getByText(/20 de dezembro de 2026/)).toBeInTheDocument()
    expect(screen.getByText(/15 de janeiro de 2027/)).toBeInTheDocument()
    expect(screen.queryByText(/7 de dezembro de 2026/)).not.toBeInTheDocument()
    expect(chamadasLista()).toHaveLength(1)
  })

  it("mostra a mensagem de lista vazia", async () => {
    suspensas = []
    renderizar()

    expect(await screen.findByText(MENSAGEM_LISTA_VAZIA)).toBeInTheDocument()
  })

  it("mostra erro amigável na consulta e permite tentar novamente", async () => {
    falharListagem = true
    renderizar()

    expect(await screen.findByText("Não foi possível carregar as datas suspensas.")).toBeInTheDocument()
    expect(screen.queryByText("stacktrace")).not.toBeInTheDocument()

    falharListagem = false
    await userEvent.click(screen.getByRole("button", { name: "Tentar novamente" }))

    expect(await screen.findByText(/20 de dezembro de 2026/)).toBeInTheDocument()
  })

  it("marcar e desmarcar checkboxes só altera o estado local, sem chamar a reativação", async () => {
    renderizar()
    await screen.findByText(/20 de dezembro de 2026/)

    await userEvent.click(caixa(/8 de dezembro/))
    await userEvent.click(caixa(/20 de dezembro/))
    await userEvent.click(caixa(/15 de janeiro/))
    await userEvent.click(caixa(/15 de janeiro/))

    expect(caixa(/8 de dezembro/)).toBeChecked()
    expect(caixa(/20 de dezembro/)).toBeChecked()
    expect(caixa(/15 de janeiro/)).not.toBeChecked()
    expect(screen.getByText(/2 selecionada\(s\)/)).toBeInTheDocument()
    expect(chamadasDelete()).toHaveLength(0)
  })

  it("impede salvar sem nenhuma data selecionada", async () => {
    renderizar()
    await screen.findByText(/20 de dezembro de 2026/)

    expect(botaoSalvar()).toBeDisabled()
    fireEvent.submit(botaoSalvar().closest("form")!)

    expect(toast.error).toHaveBeenCalledWith("Selecione ao menos uma data para reativar.")
    expect(chamadasDelete()).toHaveLength(0)
  })

  it("ao salvar reativa as datas selecionadas e as remove da lista", async () => {
    renderizar()
    await screen.findByText(/20 de dezembro de 2026/)

    await userEvent.click(caixa(/8 de dezembro/))
    await userEvent.click(caixa(/20 de dezembro/))
    await userEvent.click(botaoSalvar())

    await waitFor(() => expect(toast.success).toHaveBeenCalledWith("2 data(s) reativada(s) com sucesso!", expect.anything()))
    expect(chamadasDelete().map(([url]) => url)).toEqual([
      "/api/admin/datas-suspensas/2026-12-08",
      "/api/admin/datas-suspensas/2026-12-20",
    ])
    await waitFor(() => expect(screen.queryByText(/20 de dezembro de 2026/)).not.toBeInTheDocument())
    expect(screen.queryByText(/8 de dezembro de 2026/)).not.toBeInTheDocument()
    expect(screen.getByText(/15 de janeiro de 2027/)).toBeInTheDocument()
  })

  it("em falha parcial avisa sem sucesso global e mantém a data que falhou listada e marcada", async () => {
    statusDelete = { "2026-12-20": 500 }
    renderizar()
    await screen.findByText(/20 de dezembro de 2026/)

    await userEvent.click(caixa(/8 de dezembro/))
    await userEvent.click(caixa(/20 de dezembro/))
    await userEvent.click(botaoSalvar())

    await waitFor(() => expect(toast.warning).toHaveBeenCalledWith("1 de 2 data(s) reativada(s).", expect.anything()))
    expect(toast.success).not.toHaveBeenCalled()
    await waitFor(() => expect(screen.queryByText(/8 de dezembro de 2026/)).not.toBeInTheDocument())
    expect(caixa(/20 de dezembro/)).toBeChecked()
    expect(botaoSalvar()).toBeEnabled()
  })

  it("impede envios duplicados durante o processamento", async () => {
    renderizar()
    await screen.findByText(/20 de dezembro de 2026/)
    await userEvent.click(caixa(/20 de dezembro/))

    const form = botaoSalvar().closest("form")!
    fireEvent.submit(form)
    fireEvent.submit(form)
    fireEvent.submit(form)

    await waitFor(() => expect(toast.success).toHaveBeenCalledTimes(1))
    expect(chamadasDelete()).toHaveLength(1)
  })

  it("lista extensa rola dentro da própria área, com o botão Salvar fora dela", async () => {
    suspensas = Array.from({ length: 60 }, (_, i) => `2027-${String(Math.floor(i / 28) + 1).padStart(2, "0")}-${String((i % 28) + 1).padStart(2, "0")}`)
    renderizar()
    await waitFor(() => expect(within(lista()).getAllByRole("checkbox")).toHaveLength(60))

    expect(lista()).toHaveClass("overflow-y-auto", "max-h-72")
    expect(lista()).not.toContainElement(botaoSalvar())
    expect(screen.getByRole("dialog")).not.toHaveClass("overflow-y-auto")
  })

  it("fechar sem salvar não reativa nada", async () => {
    const { onFechar } = renderizar()
    await screen.findByText(/20 de dezembro de 2026/)
    await userEvent.click(caixa(/20 de dezembro/))

    await userEvent.click(screen.getByRole("button", { name: "Cancelar" }))

    expect(onFechar).toHaveBeenCalled()
    expect(chamadasDelete()).toHaveLength(0)
  })
})
