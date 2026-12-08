"use client"

import { useMemo, useRef, useState } from "react"
import { toast } from "sonner"
import { CalendarCheck2, Loader2, X } from "lucide-react"
import { cn } from "@/lib/utils"
import { formatarDataPorExtenso, type DataISO } from "./suspender-data"
import {
  filtrarDatasAPartirDe,
  reativarDatas,
  useDatasSuspensas,
  type DataSuspensaItemResponseDTO,
  type ResumoReativacao,
} from "./reativar-datas"

export const MENSAGEM_LISTA_VAZIA = "Não existem datas suspensas disponíveis para reativação."

interface ReativarDatasDialogProps {
  /** Hoje no fuso de São Paulo: datas anteriores não aparecem na lista. */
  dataMinima: DataISO
  onFechar: () => void
}

function listarDatas(datas: DataISO[]): string {
  return datas.map(formatarDataPorExtenso).join("; ")
}

function exibirResultado(resumo: ResumoReativacao) {
  const concluidas = resumo.reativadas.length + resumo.naoSuspensas.length
  const avisoNaoSuspensas =
    resumo.naoSuspensas.length > 0 ? `Já não estava(m) suspensa(s): ${listarDatas(resumo.naoSuspensas)}.` : undefined

  if (resumo.falhas.length === 0) {
    toast.success(
      resumo.reativadas.length > 0
        ? `${resumo.reativadas.length} data(s) reativada(s) com sucesso!`
        : "As datas selecionadas já estavam disponíveis.",
      { description: avisoNaoSuspensas }
    )
    return
  }

  const detalheFalhas = `Não reativada(s): ${listarDatas(resumo.falhas.map((f) => f.data))}. ${resumo.falhas[0].mensagem}`

  if (concluidas === 0) {
    toast.error("Não foi possível reativar as datas selecionadas.", { description: detalheFalhas })
    return
  }

  // Parcial: nunca apresentado como sucesso global.
  toast.warning(`${concluidas} de ${concluidas + resumo.falhas.length} data(s) reativada(s).`, {
    description: [detalheFalhas, avisoNaoSuspensas].filter(Boolean).join(" "),
  })
}

/**
 * Montado só enquanto aberto: fechar descarta a seleção. Marcar/desmarcar
 * apenas altera o estado local; a reativação acontece exclusivamente no
 * "Salvar".
 */
export function ReativarDatasDialog({ dataMinima, onFechar }: ReativarDatasDialogProps) {
  const { datasSuspensas, isLoadingDatasSuspensas, errorDatasSuspensas, mutateDatasSuspensas } = useDatasSuspensas()
  const [selecionadas, setSelecionadas] = useState<Set<DataISO>>(() => new Set())
  const [salvando, setSalvando] = useState(false)
  // Barra um segundo envio antes do re-render que desabilita o botão.
  const envioEmAndamentoRef = useRef(false)

  const datas = useMemo(() => filtrarDatasAPartirDe(datasSuspensas, dataMinima), [datasSuspensas, dataMinima])
  // Seleção efetiva: ignora datas que saíram da lista após uma atualização.
  const datasSelecionadas = useMemo(() => datas.filter((d) => selecionadas.has(d)), [datas, selecionadas])

  const carregandoInicial = isLoadingDatasSuspensas && datasSuspensas.length === 0

  const fechar = () => {
    if (salvando) return
    onFechar()
  }

  const alternarData = (data: DataISO) => {
    setSelecionadas((prev) => {
      const proxima = new Set(prev)
      if (proxima.has(data)) proxima.delete(data)
      else proxima.add(data)
      return proxima
    })
  }

  const handleSalvar = async (e: React.FormEvent) => {
    e.preventDefault()
    if (envioEmAndamentoRef.current) return

    if (datasSelecionadas.length === 0) {
      toast.error("Selecione ao menos uma data para reativar.")
      return
    }

    envioEmAndamentoRef.current = true
    setSalvando(true)
    try {
      const resumo = await reativarDatas(datasSelecionadas)
      const removidas = new Set<DataISO>([...resumo.reativadas, ...resumo.naoSuspensas])

      exibirResultado(resumo)

      // Só as que falharam continuam marcadas.
      setSelecionadas(new Set(resumo.falhas.map((f) => f.data)))

      // Retira as concluídas da lista na hora e revalida com o backend.
      await mutateDatasSuspensas(
        (atual?: DataSuspensaItemResponseDTO[]) => atual?.filter((item) => !removidas.has(item.dataSuspensa)),
        { revalidate: true }
      )
    } finally {
      envioEmAndamentoRef.current = false
      setSalvando(false)
    }
  }

  return (
    <div
      className="fixed inset-0 z-50 flex items-end justify-center bg-black/40 p-0 sm:items-center sm:p-4"
      onClick={fechar}
    >
      {/* O modal não rola: só a lista rola, para os botões ficarem sempre visíveis. */}
      <form
        role="dialog"
        aria-modal="true"
        aria-labelledby="titulo-reativar-datas"
        onSubmit={handleSalvar}
        className="flex max-h-[90vh] w-full max-w-sm flex-col rounded-t-2xl border border-border bg-card p-5 shadow-lg sm:rounded-2xl"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="flex shrink-0 items-start justify-between">
          <h2 id="titulo-reativar-datas" className="text-lg font-bold text-foreground">
            Reativar datas suspensas
          </h2>
          <button
            type="button"
            onClick={fechar}
            disabled={salvando}
            className="rounded-full p-1.5 text-muted-foreground hover:bg-accent disabled:opacity-60"
            aria-label="Fechar"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="mt-4 flex min-h-0 flex-1 flex-col gap-3 border-t border-border/60 pt-4 text-sm">
          <p className="shrink-0 text-muted-foreground">
            Selecione as datas que deseja disponibilizar novamente para agendamento. Os agendamentos cancelados pela
            suspensão não são restaurados.
          </p>

          <span className="shrink-0 text-xs font-medium text-muted-foreground">
            Datas suspensas {datasSelecionadas.length > 0 && `(${datasSelecionadas.length} selecionada(s))`}
          </span>

          <div
            data-testid="lista-datas-suspensas"
            className="min-h-0 max-h-72 flex-1 space-y-1 overflow-y-auto rounded-lg border border-border p-2"
          >
            {carregandoInicial ? (
              <p className="flex items-center justify-center gap-1.5 py-6 text-xs text-muted-foreground">
                <Loader2 className="h-4 w-4 animate-spin" /> Carregando datas suspensas...
              </p>
            ) : errorDatasSuspensas && datasSuspensas.length === 0 ? (
              <div className="flex flex-col items-center gap-2 py-6 text-center">
                <p className="text-xs text-destructive">{errorDatasSuspensas.message}</p>
                <button
                  type="button"
                  onClick={() => mutateDatasSuspensas()}
                  className="rounded-lg border border-border px-3 py-1.5 text-xs font-semibold text-foreground hover:bg-accent"
                >
                  Tentar novamente
                </button>
              </div>
            ) : datas.length === 0 ? (
              <p className="py-6 text-center text-xs text-muted-foreground">{MENSAGEM_LISTA_VAZIA}</p>
            ) : (
              datas.map((data) => {
                const marcada = selecionadas.has(data)
                return (
                  <label
                    key={data}
                    className={cn(
                      "flex cursor-pointer items-center gap-2 rounded-md px-1.5 py-1.5 text-sm hover:bg-accent",
                      marcada && "bg-accent",
                      salvando && "cursor-not-allowed opacity-60"
                    )}
                  >
                    <input
                      type="checkbox"
                      checked={marcada}
                      disabled={salvando}
                      onChange={() => alternarData(data)}
                      className="h-4 w-4 rounded border-border"
                    />
                    <span className={cn("flex-1 capitalize text-foreground", marcada && "font-semibold")}>
                      {formatarDataPorExtenso(data)}
                    </span>
                  </label>
                )
              })
            )}
          </div>
        </div>

        <div className="mt-5 flex shrink-0 items-center gap-2">
          <button
            type="button"
            onClick={fechar}
            disabled={salvando}
            className="h-11 flex-1 rounded-lg border border-border text-sm font-semibold text-foreground hover:bg-accent disabled:opacity-60"
          >
            Cancelar
          </button>
          <button
            type="submit"
            disabled={salvando || carregandoInicial || datasSelecionadas.length === 0}
            aria-busy={salvando}
            className="flex h-11 flex-1 items-center justify-center gap-1.5 rounded-lg bg-primary text-sm font-semibold text-primary-foreground hover:opacity-90 disabled:opacity-60"
          >
            {salvando ? <Loader2 className="h-4 w-4 animate-spin" /> : <CalendarCheck2 className="h-4 w-4" />}
            {salvando ? "Salvando..." : "Salvar"}
          </button>
        </div>
      </form>
    </div>
  )
}
