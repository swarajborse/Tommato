import { useState, type FormEvent } from 'react';
import { Bot, Send, Sparkles } from 'lucide-react';
import { demoStore } from '../services/demoStore';
import { supportService } from '../services/supportService';
import type { SupportAskResponse } from '../types/api';
import { Badge } from './Badge';
import { Button } from './Button';
import { Alert } from './Alert';

interface ChatMessage {
  id: string;
  role: 'user' | 'assistant';
  text: string;
  meta?: SupportAskResponse;
}

const QUICK_QUESTIONS = [
  'Where is my order?',
  'When will my order arrive?',
  'Why is my order late?',
];

export function SupportChatPanel({
  orderId,
  isDemo,
}: {
  orderId: string | null;
  isDemo: boolean;
}) {
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [input, setInput] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const askQuestion = async (question: string) => {
    if (!orderId || !question.trim()) return;
    setError(null);
    const trimmed = question.trim();
    const userMsg: ChatMessage = {
      id: `u-${Date.now()}`,
      role: 'user',
      text: trimmed,
    };
    setMessages((prev) => [...prev, userMsg]);
    setInput('');
    setLoading(true);
    try {
      const response = isDemo
        ? demoStore.askSupport(orderId, trimmed)
        : await supportService.ask(orderId, trimmed);
      setMessages((prev) => [
        ...prev,
        {
          id: `a-${Date.now()}`,
          role: 'assistant',
          text: response.answer,
          meta: response,
        },
      ]);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to reach support assistant');
    } finally {
      setLoading(false);
    }
  };

  const handleSubmit = (e: FormEvent) => {
    e.preventDefault();
    void askQuestion(input);
  };

  return (
    <div className="flex flex-col gap-3">
      {!orderId && (
        <Alert tone="info">
          Select or look up an order to ask grounded questions about status, ETA, or delays.
        </Alert>
      )}

      {orderId && (
        <div className="flex flex-wrap gap-1.5">
          {QUICK_QUESTIONS.map((q) => (
            <button
              key={q}
              type="button"
              disabled={loading}
              onClick={() => void askQuestion(q)}
              className="inline-flex items-center gap-1 rounded-full border border-slate-200 bg-slate-50 px-2.5 py-1 text-[11px] font-medium text-slate-700 transition-colors hover:border-tomato-200 hover:bg-tomato-50 hover:text-tomato-700 disabled:opacity-50"
            >
              <Sparkles className="h-3 w-3" />
              {q}
            </button>
          ))}
        </div>
      )}

      <div className="max-h-64 min-h-[140px] space-y-2.5 overflow-y-auto rounded-lg border border-slate-200 bg-slate-50/70 p-3">
        {messages.length === 0 ? (
          <div className="flex h-28 flex-col items-center justify-center text-center text-xs text-slate-500">
            <Bot className="mb-1.5 h-5 w-5 text-slate-400" />
            <p>Answers are grounded strictly in backend order, rider, and ETA tools.</p>
          </div>
        ) : (
          messages.map((msg) => (
            <div
              key={msg.id}
              className={msg.role === 'user' ? 'flex justify-end' : 'flex justify-start'}
            >
              <div
                className={
                  msg.role === 'user'
                    ? 'max-w-[85%] rounded-xl rounded-br-sm bg-tomato-500 px-3 py-2 text-xs text-white'
                    : 'max-w-[92%] space-y-2 rounded-xl rounded-bl-sm border border-slate-200 bg-white px-3 py-2 text-xs text-slate-800'
                }
              >
                <p className="leading-relaxed">{msg.text}</p>
                {msg.meta && (
                  <div className="flex flex-wrap items-center gap-1.5 pt-0.5">
                    <Badge tone="neutral">{msg.meta.intent}</Badge>
                    <Badge tone="sky">{msg.meta.order_status}</Badge>
                    {msg.meta.eta_available && msg.meta.eta_minutes !== null && (
                      <Badge tone="emerald">{`ETA ${msg.meta.eta_minutes} min`}</Badge>
                    )}
                    <Badge tone={msg.meta.response_source.includes('FALLBACK') || msg.meta.response_source.includes('DEMO') ? 'amber' : 'neutral'}>
                      {msg.meta.response_source}
                    </Badge>
                    {msg.meta.sources.length > 0 && (
                      <span className="text-[10px] text-slate-400">
                        sources: {msg.meta.sources.join(', ')}
                      </span>
                    )}
                  </div>
                )}
              </div>
            </div>
          ))
        )}
      </div>

      {error && <Alert tone="error">{error}</Alert>}

      <form onSubmit={handleSubmit} className="flex items-center gap-2">
        <input
          type="text"
          value={input}
          onChange={(e) => setInput(e.target.value)}
          disabled={!orderId || loading}
          placeholder={orderId ? 'Ask about this order…' : 'Select an order first'}
          className="flex-1 rounded-lg border border-slate-200 bg-white px-3 py-2 text-xs text-slate-900 placeholder:text-slate-400 focus:border-tomato-500 focus:outline-none focus:ring-2 focus:ring-tomato-100 disabled:bg-slate-50"
          maxLength={500}
        />
        <Button
          type="submit"
          size="sm"
          loading={loading}
          disabled={!orderId || !input.trim()}
          icon={<Send className="h-3.5 w-3.5" />}
        >
          Ask
        </Button>
      </form>
    </div>
  );
}
