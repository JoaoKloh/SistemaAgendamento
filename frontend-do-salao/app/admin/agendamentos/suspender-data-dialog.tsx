"use client"

import { useRef, useState } from "react"
import { toast } from "sonner"
import { AlertTriangle, CalendarX2, Loader2, X } from "lucide-react"
import {
  ehDataISOValida,
  formatarDataPorExtenso,
  solicitarSuspensaoData,
  type DataISO,
  type DataSuspensaResponseDTO,
} from "./suspender-data"

export const MENSAGEM_CONFIRMACAO_SUSPENSAO =
  "Tem certeza de que deseja suspender esta data? Os agendamentos existentes serão cancelados e os usuários afetados receberão uma notificação por e-mail."

const CLASSE_INPUT =
  "h-11 w-full rounded-lg border border-border bg-background px-3 text-base text-foreground focus:outline-none focus:ring-2 focus:ring-ring sm:text-sm"

interface SuspenderDataDialogProps {
  /** Data sugerida ao abrir (a que está em exibição no painel). */
  dataSugerida: DataISO
  /** Hoje no fuso de São Paulo: o backend recusa datas passadas. */
  dataMinima: DataISO
  onFechar: () => void
  onSuspensa: (data: DataISO, resposta: DataSuspensaResponseDTO | null) => void
}

/**
 * Montado só enquanto aberto (como os demais modais do painel), então a data
 * escolhida é descartada ao fechar ou após o sucesso.
 */
export function SuspenderDataDialog({ dataSugerida, dataMinima, onFechar, onSuspensa }: SuspenderDataDialogProps) {
  const [data, setData] = useState<string>(dataSugerida >= dataMinima ? dataSugerida : dataMinima)
  const [enviando, setEnviando] = useState(false)
  // O estado só desabilita o botão após o próximo render; o ref barra um
  // segundo envio disparado antes disso (cliques/Enter em sequência).
  const envioEmAndamentoRef = useRef(false)

  const dataValida = ehDataISOValida(data)

  const fechar = () => {
    if (enviando) return
    onFechar()
  }

  const handleSubmit = async (e: React.FormEvent) => {
    e.preventDefault()
    if (envioEmAndamentoRef.current) return

    if (!dataValida) {
      toast.error("Selecione a data que deseja suspender.")
      return
    }
    if (data < dataMinima) {
      toast.error("Não é possível suspender uma data que já passou.")
      return
    }

    const confirmado = window.confirm(`Suspender ${formatarDataPorExtenso(data)}?\n\n${MENSAGEM_CONFIRMACAO_SUSPENSAO}`)
    if (!confirmado) return

    envioEmAndamentoRef.current = true
    setEnviando(true)
    try {
      const resultado = await solicitarSuspensaoData(data)

      if (resultado.status === "sucesso") {
        const cancelados = resultado.resposta?.agendamentosCancelados
        toast.success("Data suspensa com sucesso!", {
          description:
            cancelados === undefined
              ? formatarDataPorExtenso(data)
              : `${formatarDataPorExtenso(data)} — ${cancelados} agendamento(s) cancelado(s).`,
        })
        onSuspensa(data, resultado.resposta)
        return
      }

      if (resultado.status === "ja-suspensa") {
        toast.warning(resultado.mensagem, { description: formatarDataPorExtenso(data) })
        return
      }

      toast.error(resultado.mensagem)
    } finally {
      envioEmAndamentoRef.current = false
      setEnviando(false)
    }
  }

  return (
    <div
      className="fixed inset-0 z-50 flex items-end justify-center bg-black/40 p-0 sm:items-center sm:p-4"
      onClick={fechar}
    >
      <form
        role="dialog"
        aria-modal="true"
        aria-labelledby="titulo-suspender-data"
        onSubmit={handleSubmit}
        className="max-h-[90vh] w-full max-w-sm overflow-y-auto rounded-t-2xl border border-border bg-card p-5 shadow-lg sm:rounded-2xl"
        onClick={(e) => e.stopPropagation()}
      >
        <div className="flex items-start justify-between">
          <h2 id="titulo-suspender-data" className="text-lg font-bold text-foreground">
            Suspender data
          </h2>
          <button
            type="button"
            onClick={fechar}
            disabled={enviando}
            className="rounded-full p-1.5 text-muted-foreground hover:bg-accent disabled:opacity-60"
            aria-label="Fechar"
          >
            <X className="h-4 w-4" />
          </button>
        </div>

        <div className="mt-4 space-y-3 border-t border-border/60 pt-4 text-sm">
          <label className="flex flex-col gap-1">
            <span className="text-xs font-medium text-muted-foreground">Data *</span>
            <input
              type="date"
              required
              min={dataMinima}
              value={data}
              disabled={enviando}
              onChange={(e) => setData(e.target.value)}
              className={CLASSE_INPUT}
            />
          </label>

          {dataValida && (
            <p className="text-foreground">
              Data selecionada: <span className="font-semibold capitalize">{formatarDataPorExtenso(data)}</span>
            </p>
          )}

          <div className="flex gap-2 rounded-lg border border-destructive/20 bg-destructive/10 p-3 text-destructive">
            <AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" />
            <p className="text-xs leading-relaxed">
              A data deixará de aceitar novos agendamentos. Os agendamentos existentes nesse dia serão cancelados e
              os clientes afetados receberão uma notificação por e-mail.
            </p>
          </div>
        </div>

        <div className="mt-5 flex items-center gap-2">
          <button
            type="button"
            onClick={fechar}
            disabled={enviando}
            className="h-11 flex-1 rounded-lg border border-border text-sm font-semibold text-foreground hover:bg-accent disabled:opacity-60"
          >
            Cancelar
          </button>
          <button
            type="submit"
            disabled={enviando || !dataValida}
            aria-busy={enviando}
            className="flex h-11 flex-1 items-center justify-center gap-1.5 rounded-lg border border-destructive/30 bg-destructive/10 text-sm font-semibold text-destructive hover:bg-destructive/20 disabled:opacity-60"
          >
            {enviando ? <Loader2 className="h-4 w-4 animate-spin" /> : <CalendarX2 className="h-4 w-4" />}
            {enviando ? "Suspendendo..." : "Suspender data"}
          </button>
        </div>
      </form>
    </div>
  )
}
