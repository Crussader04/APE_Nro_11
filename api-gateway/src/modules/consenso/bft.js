// APE 11 - Consenso simple y fallas bizantinas.
//
// Cada nodo envía su voto sobre la decisión a todos los demás nodos.
// Un nodo honesto envía el mismo voto a todos; un nodo bizantino envía SI a
// algunos nodos y NO a otros. Cada nodo honesto decide solo si junta un quórum
// de 2f+1 votos iguales, con f = floor((N-1)/3), que es la cantidad máxima de
// nodos bizantinos que el sistema puede tolerar si N >= 3f+1.

const DECISION = 'Aprobar Transaccion';
const SI = 'SI';
const NO = 'NO';
const SIN_DECISION = 'SIN_DECISION';

let ultimaVotacion = null;

// Generador pseudoaleatorio con semilla para que una ejecución se pueda repetir.
function crearAleatorio(semilla) {
  let a = semilla >>> 0;
  return function () {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function toleranciaMaxima(n) {
  return Math.floor((n - 1) / 3);
}

function quorum(n) {
  return 2 * toleranciaMaxima(n) + 1;
}

function cumpleCota(n, f) {
  return n >= 3 * f + 1;
}

function mezclar(lista, aleatorio) {
  const copia = [...lista];
  for (let i = copia.length - 1; i > 0; i--) {
    const j = Math.floor(aleatorio() * (i + 1));
    [copia[i], copia[j]] = [copia[j], copia[i]];
  }
  return copia;
}

// El nodo bizantino reparte los destinos al azar: a una parte le dice SI y al
// resto NO. Siempre hay al menos un SI y al menos un NO.
function votosBizantinos(destinos, aleatorio) {
  const orden = mezclar(destinos, aleatorio);
  const corte = 1 + Math.floor(aleatorio() * (orden.length - 1));
  const votos = {};
  orden.forEach((destino, i) => {
    votos[destino] = i < corte ? SI : NO;
  });
  return votos;
}

function contar(votos) {
  const si = votos.filter((v) => v === SI).length;
  const no = votos.filter((v) => v === NO).length;
  return { si, no };
}

function decidir(votos, q) {
  const { si, no } = contar(votos);
  if (si >= q) return SI;
  if (no >= q) return NO;
  return SIN_DECISION;
}

function ejecutarRonda({ numero, ids, bizantinos, coordinador, votoHonesto, aleatorio, log }) {
  const n = ids.length;
  const q = quorum(n);
  const esBizantino = (id) => bizantinos.includes(id);
  const honestos = ids.filter((id) => !esBizantino(id));

  // recibidos[destino][emisor] = voto que le llegó al destino desde el emisor
  const recibidos = {};
  ids.forEach((id) => {
    recibidos[id] = {};
  });
  const mensajes = [];

  for (const emisor of ids) {
    const destinos = ids.filter((d) => d !== emisor);
    let votos;
    if (esBizantino(emisor)) {
      votos = votosBizantinos(destinos, aleatorio);
    } else {
      votos = {};
      destinos.forEach((d) => {
        votos[d] = votoHonesto;
      });
      // Un nodo honesto también cuenta su propio voto.
      recibidos[emisor][emisor] = votoHonesto;
    }

    for (const destino of destinos) {
      recibidos[destino][emisor] = votos[destino];
      const texto = `Ronda ${numero}: Nodo ${emisor}${esBizantino(emisor) ? ' (bizantino)' : ''} -> Nodo ${destino}: ${votos[destino]}`;
      mensajes.push(texto);
      if (log) console.log(`[BFT] ${texto}`);
    }
  }

  // Solo interesa la decisión de los nodos honestos.
  const decisiones = {};
  for (const id of honestos) {
    decisiones[id] = decidir(Object.values(recibidos[id]), q);
  }

  // El coordinador recopila los votos y anuncia la decisión final.
  // Si el coordinador es bizantino puede anunciar cualquier cosa.
  const coordinadorBizantino = esBizantino(coordinador);
  const decisionFinal = coordinadorBizantino
    ? (aleatorio() < 0.5 ? SI : NO)
    : decisiones[coordinador];

  const inconsistencias = [];
  for (const id of honestos) {
    if (decisiones[id] === SIN_DECISION) {
      const { si, no } = contar(Object.values(recibidos[id]));
      inconsistencias.push(
        `Nodo ${id} no alcanzó el quórum (SI: ${si}, NO: ${no}, se necesitan ${q})`
      );
    }
  }
  const distintas = [...new Set(Object.values(decisiones))];
  if (distintas.length > 1) {
    const detalle = honestos.map((id) => `Nodo ${id}=${decisiones[id]}`).join(', ');
    inconsistencias.push(`Los nodos honestos no coinciden: ${detalle}`);
  }
  for (const id of honestos) {
    if (decisiones[id] !== decisionFinal) {
      inconsistencias.push(
        `El coordinador (Nodo ${coordinador}) anunció ${decisionFinal} pero el Nodo ${id} decidió ${decisiones[id]}`
      );
    }
  }

  const consensoHonesto = distintas.length === 1 && distintas[0] !== SIN_DECISION;
  const consenso = consensoHonesto && distintas[0] === decisionFinal;

  const votosRecibidos = {};
  for (const id of ids) {
    votosRecibidos[id] = { ...recibidos[id], ...contar(Object.values(recibidos[id])) };
  }

  if (log) {
    console.log(
      `[BFT] Ronda ${numero}: decisión final ${decisionFinal}, consenso ${consenso ? 'SI' : 'NO'}, inconsistencias ${inconsistencias.length}`
    );
    inconsistencias.forEach((i) => console.log(`[BFT]   - ${i}`));
  }

  return {
    ronda: numero,
    votosRecibidos,
    decisionesHonestas: decisiones,
    decisionFinal,
    coordinadorBizantino,
    consensoHonesto,
    consenso,
    inconsistencias,
    mensajes,
  };
}

function validar({ nodos, bizantinos, rondas, coordinador, votoHonesto }) {
  if (!Number.isInteger(nodos) || nodos < 4 || nodos > 20) {
    throw new Error('nodos debe ser un entero entre 4 y 20');
  }
  if (!Number.isInteger(rondas) || rondas < 1 || rondas > 200) {
    throw new Error('rondas debe ser un entero entre 1 y 200');
  }
  if (!Array.isArray(bizantinos) || new Set(bizantinos).size !== bizantinos.length) {
    throw new Error('bizantinos debe ser una lista de IDs sin repetir');
  }
  for (const id of bizantinos) {
    if (!Number.isInteger(id) || id < 1 || id > nodos) {
      throw new Error(`El nodo bizantino ${id} no existe (IDs de 1 a ${nodos})`);
    }
  }
  if (bizantinos.length >= nodos) {
    throw new Error('Debe quedar al menos un nodo honesto');
  }
  if (!Number.isInteger(coordinador) || coordinador < 1 || coordinador > nodos) {
    throw new Error(`El coordinador ${coordinador} no existe`);
  }
  if (![SI, NO].includes(votoHonesto)) {
    throw new Error('votoHonesto debe ser SI o NO');
  }
}

function ejecutarVotacion({
  nodos = 4,
  bizantinos = [2, 3],
  rondas = 5,
  coordinador,
  votoHonesto = SI,
  semilla = Date.now(),
  log = true,
  guardar = true,
} = {}) {
  coordinador = coordinador ?? nodos;
  validar({ nodos, bizantinos, rondas, coordinador, votoHonesto });

  const ids = Array.from({ length: nodos }, (_, i) => i + 1);
  const aleatorio = crearAleatorio(semilla);
  const f = bizantinos.length;

  if (log) {
    console.log(
      `[BFT] Decisión: ${DECISION} | N=${nodos} | bizantinos=[${bizantinos.join(', ')}] | coordinador=Nodo ${coordinador} | quórum=${quorum(nodos)} | N>=3f+1: ${cumpleCota(nodos, f) ? 'cumple' : 'no cumple'}`
    );
  }

  const resultados = [];
  for (let r = 1; r <= rondas; r++) {
    resultados.push(
      ejecutarRonda({ numero: r, ids, bizantinos, coordinador, votoHonesto, aleatorio, log })
    );
  }

  const conConsenso = resultados.filter((r) => r.consenso).length;
  const conInconsistencias = resultados.filter((r) => r.inconsistencias.length > 0).length;

  const votacion = {
    decision: DECISION,
    nodos,
    bizantinos,
    coordinador,
    votoHonesto,
    semilla,
    toleranciaMaxima: toleranciaMaxima(nodos),
    quorum: quorum(nodos),
    cumpleCota: cumpleCota(nodos, f),
    resumen: {
      rondas,
      rondasConConsenso: conConsenso,
      rondasConInconsistencias: conInconsistencias,
      porcentajeConsenso: Math.round((conConsenso / rondas) * 1000) / 10,
      porcentajeInconsistencias: Math.round((conInconsistencias / rondas) * 1000) / 10,
    },
    rondas: resultados,
  };

  if (guardar) ultimaVotacion = votacion;
  return votacion;
}

function obtenerUltimaVotacion() {
  return ultimaVotacion;
}

// Parte 4: mismos parámetros con 0, 1 y 2 bizantinos sobre 4 nodos, y además
// 7 nodos con 2 y 3 bizantinos para ver el límite N >= 3f+1 en otro tamaño.
// Los bizantinos son los nodos 2, 3, ... para que el coordinador (el de mayor
// ID según Bully) siga siendo honesto.
function evaluar({ rondas = 20, semilla = 11, coordinadorN4 = 4 } = {}) {
  const escenarios = [
    { nodos: 4, f: 0 },
    { nodos: 4, f: 1 },
    { nodos: 4, f: 2 },
    { nodos: 7, f: 2 },
    { nodos: 7, f: 3 },
  ];

  const filas = escenarios.map(({ nodos, f }) => {
    const bizantinos = Array.from({ length: f }, (_, i) => i + 2);
    const coordinador = nodos === 4 ? coordinadorN4 : nodos;
    const v = ejecutarVotacion({
      nodos,
      bizantinos,
      rondas,
      coordinador,
      semilla,
      log: false,
      guardar: false,
    });
    console.log(
      `[BFT] Evaluación N=${nodos} f=${f}: consenso en ${v.resumen.rondasConConsenso}/${rondas} rondas (${v.cumpleCota ? 'cumple' : 'no cumple'} N>=3f+1)`
    );
    return {
      nodos,
      bizantinos: f,
      idsBizantinos: bizantinos,
      coordinador,
      toleranciaMaxima: v.toleranciaMaxima,
      quorum: v.quorum,
      cumpleCota: v.cumpleCota,
      ...v.resumen,
    };
  });

  return { decision: DECISION, semilla, filas };
}

function evaluacionACsv(evaluacion) {
  const cabecera = [
    'nodos',
    'bizantinos',
    'tolerancia_maxima',
    'quorum',
    'cumple_3f1',
    'rondas',
    'rondas_consenso',
    'rondas_inconsistentes',
    'porcentaje_consenso',
    'porcentaje_inconsistencias',
  ];
  const lineas = evaluacion.filas.map((f) =>
    [
      f.nodos,
      f.bizantinos,
      f.toleranciaMaxima,
      f.quorum,
      f.cumpleCota ? 'SI' : 'NO',
      f.rondas,
      f.rondasConConsenso,
      f.rondasConInconsistencias,
      f.porcentajeConsenso,
      f.porcentajeInconsistencias,
    ].join(',')
  );
  return [cabecera.join(','), ...lineas].join('\n') + '\n';
}

module.exports = {
  DECISION,
  ejecutarVotacion,
  obtenerUltimaVotacion,
  evaluar,
  evaluacionACsv,
  toleranciaMaxima,
  quorum,
  cumpleCota,
};
