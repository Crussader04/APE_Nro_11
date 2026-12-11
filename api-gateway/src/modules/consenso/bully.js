
const nodos = [
    { id: 1, activo: true },
    { id: 2, activo: true },
    { id: 3, activo: true },
    { id: 4, activo: true }
];

let coordinador = null;
let mensajes = [];

function registrar(mensaje) {
    mensajes.push(mensaje);
    console.log(`[BULLY] ${mensaje}`);
}

function elegirCoordinador(idIniciador) {
    const iniciador = nodos.find(
        n => n.id === idIniciador && n.activo
    );

    if (!iniciador) {
        throw new Error("Nodo iniciador no disponible");
    }

    const superiores = nodos.filter(
        n => n.id > idIniciador
    );

    const respuestas = [];

    for (const nodo of superiores) {
        registrar(
            `Nodo ${idIniciador} -> Nodo ${nodo.id}: ELECTION`
        );

        if (nodo.activo) {
            registrar(
                `Nodo ${nodo.id} -> Nodo ${idIniciador}: OK`
            );
            respuestas.push(nodo);
        }
    }

    if (respuestas.length === 0) {
        coordinador = idIniciador;

        for (const nodo of nodos) {
            if (nodo.activo && nodo.id !== coordinador) {
                registrar(
                    `Nodo ${coordinador} -> Nodo ${nodo.id}: COORDINATOR`
                );
            }
        }

        registrar(`Coordinador elegido: Nodo ${coordinador}`);
        return coordinador;
    }

    return elegirCoordinador(respuestas[0].id);
}

// Si no se indica iniciador, la elección la arranca el nodo activo de menor ID.
function iniciarEleccion(id) {
    const iniciador = id ?? nodos.find(n => n.activo)?.id;
    if (iniciador === undefined) {
        throw new Error("No hay nodos activos");
    }
    mensajes = [];
    coordinador = null;
    return elegirCoordinador(iniciador);
}

// Permite simular la caída (o recuperación) de un nodo para repetir la elección.
function cambiarEstadoNodo(id, activo) {
    const nodo = nodos.find(n => n.id === id);
    if (!nodo) {
        throw new Error(`No existe el nodo ${id}`);
    }
    nodo.activo = Boolean(activo);
    console.log(`[BULLY] Nodo ${id} ahora está ${nodo.activo ? "activo" : "inactivo"}`);
    return obtenerEstado();
}

function obtenerEstado() {
    return {
        coordinador,
        nodos: nodos.map(n => ({
            ...n,
            rol: n.id === coordinador
                ? "COORDINADOR"
                : "PARTICIPANTE"
        })),
        mensajes
    };
}

module.exports = {
    iniciarEleccion,
    cambiarEstadoNodo,
    obtenerEstado
};
