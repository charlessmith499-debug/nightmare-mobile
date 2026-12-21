"""Independent candidate for the MiniMax image embedding insertion only."""
from pathlib import Path
import sys

def move_embedding(source):
    anchor='                    image_embeds.emplace_back(image_embed_idx, image_embed);'
    if source.count('                auto add_vision_outputs =')!=1:
        raise ValueError('Expected one H3 insertion')
    start=source.index('                auto add_vision_outputs =')
    end=source.index('\n                };',start)
    block=source[start:end]
    if block.count(anchor)!=1 or block.count('image_embed.shape()[1]')!=2:
        raise ValueError('Unexpected H3 embedding layout')
    new=block.replace('image_embed.shape()[1]','token_count').replace(
        anchor,'''                    const auto token_count = image_embed.shape()[1];
                    image_embeds.emplace_back(image_embed_idx, std::move(image_embed));''')
    return source[:start]+new+source[end:]

if __name__=='__main__':
    path=Path(sys.argv[1])/'src/conditioning/conditioner.hpp'
    path.write_text(move_embedding(path.read_text()))
