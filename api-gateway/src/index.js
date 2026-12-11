const fs = require('fs');
const path = require('path');
const express = require('express');
const cors = require('cors');
const { ApolloServer } = require('@apollo/server');
const { expressMiddleware } = require('@apollo/server/express4');

const config = require('./config');
const bully = require('./modules/consenso/bully');
const bft = require('./modules/consenso/bft');
const { crearContexto } = require('./context');
const { formatearError } = require('./errors');

// Une los resolvers de cada carpeta de modules/. Para agregar un módulo
// basta con crear modules/<nombre>/resolvers.js; no hace falta tocar este archivo.
function cargarResolvers() {
  const carpeta = path.join(__dirname, 'modules');
  const unidos = {};
  for (const nombre of fs.readdirSync(carpeta)) {
    const archivo = path.join(carpeta, nombre, 'resolvers.js');
    if (!fs.existsSync(archivo)) continue;
    const resolvers = require(archivo);
    for (const [tipo, campos] of Object.entries(resolvers)) {
      unidos[tipo] = { ...(unidos[tipo] || {}), ...campos };
    }
    console.log(`[gateway] Módulo cargado: ${nombre}`);
  }
  return unidos;
}

async function iniciar() {
  const typeDefs = fs.readFileSync(path.join(__dirname, 'schema', 'schema.graphql'), 'utf8');

  const servidor = new ApolloServer({
    typeDefs,
    resolvers: cargarResolvers(),
    formatError: formatearError,
    introspection: true,
    includeStacktraceInErrorResponses: false,
  });
  await servidor.start();

  // Apollo Sandbox se abre desde estos orígenes, por eso se permiten además del frontend.
  const origenes = [
    ...config.corsOrigin,
    'https://sandbox.embed.apollographql.com',
    'https://studio.apollographql.com',
  ];

  const app = express();

  // APE 11 - Elección de coordinador (Bully) y consenso con fallas bizantinas
  bully.iniciarEleccion(1);
  app.use('/consenso', express.json());

  const responder = (res, accion) => {
    try {
      res.json(accion());
    } catch (error) {
      res.status(400).json({ error: error.message });
    }
  };

  app.get('/consenso/estado', (req, res) => res.json(bully.obtenerEstado()));

  app.post('/consenso/eleccion', (req, res) =>
    responder(res, () => {
      bully.iniciarEleccion(req.body?.iniciador);
      return bully.obtenerEstado();
    })
  );

  // Body: { "activo": false } para simular la caída de un nodo.
  app.put('/consenso/nodos/:id', (req, res) =>
    responder(res, () => bully.cambiarEstadoNodo(Number(req.params.id), req.body?.activo))
  );

  // Body opcional: { "nodos": 4, "bizantinos": [2,3], "rondas": 5, "semilla": 123 }
  // Con 4 nodos el coordinador es el elegido por Bully.
  app.post('/consenso/votacion', (req, res) =>
    responder(res, () => {
      const opciones = req.body || {};
      const nodos = opciones.nodos ?? 4;
      const coordinador = nodos === 4 ? bully.obtenerEstado().coordinador ?? undefined : undefined;
      return bft.ejecutarVotacion({ ...opciones, nodos, coordinador, log: true, guardar: true });
    })
  );

  app.get('/consenso/votacion/resultados', (req, res) => {
    const ultima = bft.obtenerUltimaVotacion();
    if (!ultima) return res.status(404).json({ error: 'Aún no se ejecutó ninguna votación' });
    res.json(ultima);
  });

  const opcionesEvaluacion = (req) => ({
    rondas: req.query.rondas ? Number(req.query.rondas) : undefined,
    semilla: req.query.semilla ? Number(req.query.semilla) : undefined,
    coordinadorN4: bully.obtenerEstado().coordinador ?? undefined,
  });

  app.get('/consenso/evaluacion', (req, res) =>
    responder(res, () => bft.evaluar(opcionesEvaluacion(req)))
  );

  app.get('/consenso/evaluacion.csv', (req, res) => {
    try {
      const csv = bft.evaluacionACsv(bft.evaluar(opcionesEvaluacion(req)));
      res.type('text/csv').send(csv);
    } catch (error) {
      res.status(400).json({ error: error.message });
    }
  });

  app.get('/health', (req, res) => res.json({ servicio: 'api-gateway', estado: 'UP' }));
  app.use(
    '/graphql',
    cors({ origin: origenes }),
    express.json(),
    expressMiddleware(servidor, { context: crearContexto })
  );

  app.listen(config.puerto, () => {
    console.log(`[gateway] GraphQL en http://localhost:${config.puerto}/graphql`);
  });
}

iniciar().catch((error) => {
  console.error('[gateway] No pudo arrancar:', error.message);
  process.exit(1);
});
