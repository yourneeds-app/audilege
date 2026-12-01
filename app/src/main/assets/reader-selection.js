// Selection anchors reference the book's original DOM. Painting never inserts text nodes.
(() => {
    function point(node, offset) {
        const path = [];
        while (node && node !== document.documentElement) {
            const parent = node.parentNode;
            if (!parent) return null;
            let elements = 0, prior = 0;
            for (const other of parent.childNodes) {
                if (other === node) break;
                if (other.nodeType === 1) { elements++; prior = 0; }
                else if (other.nodeType === 3) prior += other.length;
            }
            path.unshift(node.nodeType === 3 ? (2*elements+1)+":"+(prior+offset) : 2*elements+2);
            node = parent;
        }
        return "/" + path.join("/");
    }
    function resolve(cfi) {
        if (!cfi) return null;
        let node=document.documentElement, offset=0;
        for (const part of cfi.slice(1).split("/")) {
            const [n,at] = part.split(":").map(Number);
            if (!node || !n) return null;
            if (n % 2 === 0) node=node.children[n/2-1];
            else {
                let i=0, found=null;
                offset=at||0;
                for (const child of node.childNodes) {
                    if (child.nodeType===1) i++;
                    if (child.nodeType!==3 || 2*i+1!==n) continue;
                    if (offset<=child.length) { found=child; break; }
                    offset-=child.length;
                }
                node=found;
            }
        }
        return node?.nodeType===3 ? [node,offset] : null;
    }
    function capture(x,y,id) {
        let range, selection=getSelection();
        if (selection.rangeCount && !selection.isCollapsed) range=selection.getRangeAt(0).cloneRange();
        else {
            range=document.caretRangeFromPoint(x,y);
            if (id) {
                const element=document.getElementById(id);
                const first=element && document.createTreeWalker(element,NodeFilter.SHOW_TEXT).nextNode();
                if (first) { range=document.createRange(); range.setStart(first,0); range.collapse(true); }
            }
            const node=range?.startContainer;
            if (node?.nodeType!==3) return null;
            const part=[...node.data.matchAll(/[\p{L}\p{M}\p{N}'’-]+/gu)]
                .find(m=>m.index<=range.startOffset && range.startOffset<=m.index+m[0].length);
            if (!part) return null;
            range.setStart(node,part.index); range.setEnd(node,part.index+part[0].length);
        }
        const quote=range.toString();
        if (!quote.trim() || !document.body.contains(range.commonAncestorContainer) || quote.length>4000) return null;
        const ids=[];
        for(let e=range.startContainer.parentElement;e&&e!==document.body;e=e.parentElement) if(e.id)ids.push(e.id);
        return {label:quote,ids,cfi:point(range.startContainer,range.startOffset),endCfi:point(range.endContainer,range.endOffset)};
    }
    function paint(marks) {
        if (!globalThis.CSS?.highlights || !globalThis.Highlight) return;
        const result=new Highlight();
        for (const mark of marks) {
            const start=resolve(mark[0]),end=resolve(mark[1]);
            if (!start || !end) continue;
            const range=document.createRange();
            range.setStart(...start); range.setEnd(...end);
            if (range.toString()===mark[2]) result.add(range);
        }
        CSS.highlights.set("audilege-note",result);
    }
    function extend(startCfi,firstEndCfi,x,y) {
        const selected=getSelection();selected.removeAllRanges();
        const next=capture(x,y,null);
        if(!next)return null;
        const a=resolve(startCfi),b=resolve(firstEndCfi),c=resolve(next.cfi),d=resolve(next.endCfi);
        if(!a||!b||!c||!d)return null;
        const range=document.createRange(),last=document.createRange();
        range.setStart(...a);range.setEnd(...b);last.setStart(...c);last.setEnd(...d);
        if(range.compareBoundaryPoints(Range.START_TO_START,last)<=0)range.setEnd(...d);
        else range.setStart(...c);
        if(range.toString().length>4000)return null;
        selected.addRange(range);
        const result=capture(x,y,null);selected.removeAllRanges();
        return result;
    }
    window.audilegeSelection={capture,paint,extend};
})();
